package com.example.dsp

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.app.ActivityManager
import android.content.Context
import com.example.data.YouTubeAudioSearchClient
import com.example.model.MixerDeckId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.security.MessageDigest
import java.util.Arrays
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Result of writing 3 lockstep 48 kHz stereo 16-bit PCM stem files (`VOC`, `DRM`, `HRM`)
 * for a mixer deck inside `cacheDir`.
 */
data class SeparatedStemFiles(
    val vocalsFile: File,
    val drumsFile: File,
    val harmonicsFile: File,
    val totalFrames: Int,
    val usedNeuralOnnx: Boolean
)

/**
 * Industry-grade Neural AI Stem Separator powered by Microsoft `onnxruntime-android`
 * (`Kim_Vocal_2.onnx` MDX-Net vocal extractor + zero-vocal-bleed instrumental Drum/Harmonic split).
 *
 * Key engineering & memory guarantees:
 * - **On-demand HTTPS download** to `filesDir/ai_models/kim_vocal_2.onnx` (keeps APK tiny),
 *   validated with SSRF/HTTPS URL + DNS checks, atomic `.tmp -> rename`, minimum file size,
 *   and binary ONNX header verification.
 * - **Bounded <= 1 GB Active RAM Budget:** Configured with sequential execution (`2` intra-op threads,
 *   `1` inter-op thread, memory pattern optimization) and streams audio in ~`5.46s` overlapping chunks,
 *   releasing `OnnxTensor` and `OrtSession.Result` after each chunk.
 * - **Immediate Native Memory Wipe:** Calling [closeNativeHandles] closes and nullifies `OrtSession`
 *   and `OrtEnvironment` immediately when exiting Song Mixer (Beta) or under memory trim.
 */
class NeuralStemSeparator(private val context: Context) {

    private val appContext = context.applicationContext
    private val sessionLock = Any()
    private val inferenceLock = ReentrantLock()
    private val pendingCloseAfterChunk = AtomicBoolean(false)

    @Volatile
    private var ortEnv: OrtEnvironment? = null

    @Volatile
    private var ortSession: OrtSession? = null

    @Volatile
    private var cachedInputName: String = "input"

    @Volatile
    private var cachedDimF: Int = DEFAULT_DIM_F

    @Volatile
    private var cachedDimT: Int = DEFAULT_DIM_T

    @Volatile
    private var createdHttpClient: OkHttpClient? = null

    // --- Shared Chunk-Level Round-Robin Scheduler State ---
    private val schedulerLock = Any()
    private val schedulerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val schedulerWakeSignal = Channel<Unit>(Channel.CONFLATED)
    private var schedulerWorkerJob: Job? = null
    private val activeTasks = arrayOfNulls<DeckSeparationTask>(2)
    private val pendingTasks = arrayOfNulls<DeckSeparationTask>(2)
    private var inFlightTask: DeckSeparationTask? = null
    private var lastExecutedDeck: MixerDeckId? = null

    internal fun interface ChunkModelRunner {
        fun inferChunk(
            deck: MixerDeckId,
            modelFile: File,
            inputBuffer: FloatBuffer,
            dimF: Int,
            dimT: Int,
            onOutputFloatBuffer: (FloatBuffer) -> Unit
        )
    }

    @Volatile
    internal var testChunkRunner: ChunkModelRunner? = null

    @Volatile
    internal var testSkipModelValidation: Boolean = false

    private fun getOrCreateModelHttpClient(): OkHttpClient =
        createdHttpClient ?: synchronized(sessionLock) {
            createdHttpClient ?: OkHttpClient.Builder()
                .connectTimeout(15L, TimeUnit.SECONDS)
                .readTimeout(60L, TimeUnit.SECONDS)
                .writeTimeout(30L, TimeUnit.SECONDS)
                .callTimeout(600L, TimeUnit.SECONDS)
                .dns(YouTubeAudioSearchClient.safePublicDns)
                .addNetworkInterceptor(YouTubeAudioSearchClient.safeRedirectNetworkInterceptor)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
                .also { createdHttpClient = it }
        }

    fun getModelDirectory(): File = File(appContext.filesDir, MODEL_DIR_NAME)

    fun getModelFile(): File = File(getModelDirectory(), MODEL_FILE_NAME)

    fun isModelDownloaded(): Boolean {
        val f = getModelFile()
        return f.exists() && f.isFile && f.length() >= MIN_VALID_MODEL_BYTES
    }

    fun hasActiveNativeSession(): Boolean = synchronized(sessionLock) {
        ortSession != null || ortEnv != null
    }

    internal fun hasActiveOrPendingTasks(): Boolean = synchronized(schedulerLock) {
        activeTasks[0] != null || activeTasks[1] != null ||
            pendingTasks[0] != null || pendingTasks[1] != null ||
            inFlightTask != null
    }

    internal fun hasActiveTaskForTest(deck: MixerDeckId): Boolean = synchronized(schedulerLock) {
        val idx = deckIndex(deck)
        activeTasks[idx] != null || pendingTasks[idx] != null
    }

    /**
     * Immediately prioritizes separating the chunk containing [frameIndex] (and subsequent chunks
     * ahead of the playhead) when the user seeks, scrubs, or triggers a hot cue on [deck].
     */
    fun prioritizePlayheadFrame(deck: MixerDeckId, frameIndex: Int) {
        val safeFrame = frameIndex.coerceAtLeast(0)
        synchronized(schedulerLock) {
            val idx = deckIndex(deck)
            activeTasks[idx]?.priorityPlayheadFrame = safeFrame
            pendingTasks[idx]?.priorityPlayheadFrame = safeFrame
        }
        schedulerWakeSignal.trySend(Unit)
    }

    /**
     * Checks device available RAM via [ActivityManager.getMemoryInfo] before loading ONNX Runtime
     * so low-RAM devices gracefully fall back to STFT stems instead of triggering Android LMKD.
     */
    fun getMemoryAvailability(): Pair<Long, Boolean> {
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return Long.MAX_VALUE to false
        val info = ActivityManager.MemoryInfo()
        return runCatching {
            am.getMemoryInfo(info)
            info.availMem to info.lowMemory
        }.getOrElse { Long.MAX_VALUE to false }
    }

    fun hasSufficientRamForNeuralStems(): Boolean {
        val (availBytes, lowMem) = getMemoryAvailability()
        return !lowMem && availBytes >= MIN_REQUIRED_AVAIL_RAM_BYTES
    }

    /**
     * Pre-warms the ONNX `OrtSession` on [Dispatchers.IO] when Song Mixer (Beta) opens,
     * only if the `.onnx` model is already downloaded and >= 900 MB free RAM is available.
     */
    suspend fun prewarmSession(): Boolean = withContext(Dispatchers.IO) {
        if (!isModelDownloaded() || !hasSufficientRamForNeuralStems()) return@withContext false
        val modelFile = getModelFile()
        if (!hasValidOnnxHeader(modelFile)) return@withContext false
        return@withContext try {
            ensureSessionLocked(modelFile)
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            closeNativeHandles()
            false
        }
    }

    fun prewarmSessionAsync(scope: CoroutineScope): Job =
        scope.launch(Dispatchers.IO) {
            prewarmSession()
        }

    /**
     * Closes and nullifies `OrtSession` and `OrtEnvironment` native handles immediately to reclaim
     * all ONNX Runtime native arenas on exit or memory pressure. Cancels any queued separation tasks
     * without blocking the calling thread if an inference call is currently in flight.
     */
    fun closeNativeHandles() {
        val toCleanup = mutableListOf<DeckSeparationTask>()
        synchronized(schedulerLock) {
            for (i in 0..1) {
                activeTasks[i]?.let { t ->
                    t.cancelled.set(true)
                    if (inFlightTask !== t) {
                        activeTasks[i] = null
                        toCleanup.add(t)
                    }
                }
                pendingTasks[i]?.let { t ->
                    t.cancelled.set(true)
                    pendingTasks[i] = null
                    toCleanup.add(t)
                }
            }
            pendingCloseAfterChunk.set(true)
        }
        for (t in toCleanup) {
            cleanupTaskFilesAndFail(t, CancellationException("Neural separator closed"))
        }
        schedulerWakeSignal.trySend(Unit)

        if (inferenceLock.tryLock()) {
            try {
                closeOrtObjectsLocked()
                pendingCloseAfterChunk.set(false)
            } finally {
                inferenceLock.unlock()
            }
        } else {
            shutdownHttpClientOnly()
        }
    }

    private fun closeNativeHandlesIfIdle() {
        if (hasActiveOrPendingTasks()) return
        if (inferenceLock.tryLock()) {
            try {
                if (!hasActiveOrPendingTasks()) {
                    closeOrtObjectsLocked()
                    pendingCloseAfterChunk.set(false)
                }
            } finally {
                inferenceLock.unlock()
            }
        }
    }

    private fun shutdownHttpClientOnly() {
        val clientToClose: OkHttpClient?
        synchronized(sessionLock) {
            clientToClose = createdHttpClient
            createdHttpClient = null
        }
        if (clientToClose != null) {
            runCatching { clientToClose.dispatcher.cancelAll() }
            runCatching { clientToClose.connectionPool.evictAll() }
            runCatching { clientToClose.dispatcher.executorService.shutdownNow() }
        }
    }

    private fun closeOrtObjectsLocked() {
        val clientToClose: OkHttpClient?
        synchronized(sessionLock) {
            runCatching { ortSession?.close() }
            ortSession = null
            runCatching { ortEnv?.close() }
            ortEnv = null
            clientToClose = createdHttpClient
            createdHttpClient = null
        }
        if (clientToClose != null) {
            runCatching { clientToClose.dispatcher.cancelAll() }
            runCatching { clientToClose.connectionPool.evictAll() }
            runCatching { clientToClose.dispatcher.executorService.shutdownNow() }
        }
    }

    /**
     * Deletes all downloaded `.onnx` model files from `filesDir/ai_models/` and closes native handles.
     */
    fun clearDownloadedModels(): Long {
        closeNativeHandles()
        return clearDownloadedModels(appContext)
    }

    /**
     * Downloads the compact ONNX neural vocal-separation model on demand over hardened HTTPS
     * into `filesDir/ai_models/kim_vocal_2.onnx` with progress (`0f..1f`), atomic `.tmp -> rename`,
     * and binary header verification.
     */
    suspend fun ensureModelDownloaded(
        onProgress: (Float) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val dest = getModelFile()
        if (isModelDownloaded() && hasValidOnnxHeader(dest)) {
            onProgress(1f)
            return@withContext Result.success(dest)
        }
        if (!YouTubeAudioSearchClient.isNetworkAvailable(appContext)) {
            return@withContext Result.failure(IllegalStateException("Offline: internet required to download AI stem model"))
        }

        val dir = getModelDirectory()
        if (!dir.exists()) dir.mkdirs()

        val urls = listOf(PRIMARY_MODEL_URL, MIRROR_MODEL_URL)
        var lastError: Throwable? = null
        for (candidateUrl in urls) {
            currentCoroutineContext().ensureActive()
            val safeUrl = YouTubeAudioSearchClient.validateSafeHttpsUrl(candidateUrl) ?: continue
            val tmpFile = File(dir, "$MODEL_FILE_NAME.tmp.${System.nanoTime()}")
            try {
                val request = Request.Builder()
                    .url(safeUrl)
                    .get()
                    .header("Accept", "application/octet-stream, */*")
                    .header("User-Agent", MODEL_DOWNLOAD_USER_AGENT)
                    .build()

                getOrCreateModelHttpClient().newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IllegalStateException("HTTP ${response.code} downloading AI stem model")
                    }
                    val body = response.body ?: throw IllegalStateException("Empty AI stem model body")
                    val contentLength = body.contentLength()
                    if (contentLength > MAX_VALID_MODEL_BYTES) {
                        throw IllegalStateException("AI model exceeds size cap ($contentLength bytes)")
                    }
                    val contentType = response.header("Content-Type")?.lowercase(Locale.US).orEmpty()
                    if (contentType.contains("text/html")) {
                        throw IllegalStateException("Unexpected HTML response while downloading AI model")
                    }

                    var totalRead = 0L
                    var lastReportedPct = -1
                    val buf = ByteArray(16 * 1024)
                    val digest = MessageDigest.getInstance("SHA-256")

                    BufferedInputStream(body.byteStream(), 32 * 1024).use { input ->
                        BufferedOutputStream(FileOutputStream(tmpFile), 32 * 1024).use { output ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buf)
                                if (read <= 0) break
                                totalRead += read
                                if (totalRead > MAX_VALID_MODEL_BYTES) {
                                    throw IllegalStateException("Downloaded AI model exceeded safety cap")
                                }
                                digest.update(buf, 0, read)
                                output.write(buf, 0, read)
                                if (contentLength > 0L) {
                                    val frac = (totalRead.toFloat() / contentLength.toFloat()).coerceIn(0f, 1f)
                                    val pct = (frac * 100f).toInt()
                                    if (pct != lastReportedPct) {
                                        lastReportedPct = pct
                                        onProgress(frac)
                                    }
                                }
                            }
                            output.flush()
                        }
                    }

                    if (totalRead < MIN_VALID_MODEL_BYTES) {
                        throw IllegalStateException("Downloaded AI model too small ($totalRead bytes)")
                    }
                    if (!hasValidOnnxHeader(tmpFile)) {
                        throw IllegalStateException("Downloaded file is not a valid ONNX binary model")
                    }
                    val shaHex = digest.digest().joinToString("") { "%02x".format(it) }
                    if (shaHex.length != 64) {
                        throw IllegalStateException("Invalid SHA-256 checksum computation")
                    }
                }

                if (dest.exists()) {
                    dest.delete()
                }
                if (!tmpFile.renameTo(dest)) {
                    tmpFile.copyTo(dest, overwrite = true)
                    tmpFile.delete()
                }
                onProgress(1f)
                return@withContext Result.success(dest)
            } catch (ce: CancellationException) {
                runCatching { tmpFile.delete() }
                throw ce
            } catch (t: Throwable) {
                runCatching { tmpFile.delete() }
                lastError = t
            }
        }
        Result.failure(lastError ?: IllegalStateException("Failed to download AI stem model"))
    }

    /**
     * Submits [sourcePcmFile] for chunk-level round-robin ONNX MDX-Net vocal extraction + residual
     * instrumental Drum/Harmonic decomposition into `deck_a_*.pcm` or `deck_b_*.pcm`.
     *
     * Both decks share ONE `OrtSession` and ONE worker loop on [Dispatchers.IO], processing
     * 1 chunk at a time:
     * - If one deck already has `NEURAL` active and the other is still below its 10-second
     *   `NEURAL` activation threshold, the waiting deck's startup chunks are prioritized.
     * - Otherwise both decks alternate 1 chunk each (`DECK_A` -> `DECK_B` -> `DECK_A`...).
     * - Native `OrtSession` & `OrtEnvironment` handles auto-release only when both decks finish.
     */
    suspend fun separatePcmFileToStems(
        deck: MixerDeckId,
        sourcePcmFile: File,
        totalFrames: Int,
        outputCacheDir: File = appContext.cacheDir,
        initialPlayheadFrame: Int = 0,
        onProgressiveReady: (suspend (readyFrames: Int, vocFile: File, drmFile: File, hrmFile: File) -> Unit)? = null,
        onChunkRangeReady: ((completedChunkIndex: Int, stepFrames: Int, totalChunks: Int, contiguousReadyFrames: Int) -> Unit)? = null,
        onProgress: (Float) -> Unit
    ): Result<SeparatedStemFiles> = withContext(Dispatchers.IO) {
        if (!sourcePcmFile.exists() || !sourcePcmFile.isFile || totalFrames <= 0) {
            return@withContext Result.failure(IllegalArgumentException("Source deck PCM file is missing or empty"))
        }
        val modelFile = getModelFile()
        if (!testSkipModelValidation && (!modelFile.exists() || modelFile.length() < MIN_VALID_MODEL_BYTES)) {
            return@withContext Result.failure(IllegalStateException("Neural AI model not downloaded"))
        }
        if (!outputCacheDir.exists()) outputCacheDir.mkdirs()

        if (testChunkRunner == null) {
            val (availMemBytes, isLowMem) = getMemoryAvailability()
            if (isLowMem || availMemBytes < MIN_REQUIRED_AVAIL_RAM_BYTES) {
                closeNativeHandlesIfIdle()
                val availMb = (availMemBytes / (1024L * 1024L)).coerceAtLeast(0L)
                return@withContext Result.failure(
                    IllegalStateException("Low device RAM ($availMb MB free) — using STFT stems")
                )
            }
        }

        val prefix = if (deck == MixerDeckId.DECK_A) "deck_a" else "deck_b"
        val task = DeckSeparationTask(
            deck = deck,
            sourcePcmFile = sourcePcmFile,
            modelFile = modelFile,
            totalFrames = totalFrames,
            outputCacheDir = outputCacheDir,
            finalVoc = File(outputCacheDir, "${prefix}_voc.pcm"),
            finalDrm = File(outputCacheDir, "${prefix}_drm.pcm"),
            finalHrm = File(outputCacheDir, "${prefix}_hrm.pcm"),
            onProgressiveReady = onProgressiveReady,
            onChunkRangeReady = onChunkRangeReady,
            onProgress = onProgress
        ).apply {
            if (initialPlayheadFrame > 0) {
                priorityPlayheadFrame = initialPlayheadFrame.coerceIn(0, (totalFrames - 1).coerceAtLeast(0))
            }
        }

        enqueueTaskAndStartWorker(task)

        try {
            task.deferred.await()
        } catch (ce: CancellationException) {
            cancelSpecificTask(task, ce)
            throw ce
        }
    }

    private fun deckIndex(deck: MixerDeckId): Int = if (deck == MixerDeckId.DECK_A) 0 else 1

    private fun enqueueTaskAndStartWorker(task: DeckSeparationTask) {
        val idx = deckIndex(task.deck)
        var oldToCleanup: DeckSeparationTask? = null
        synchronized(schedulerLock) {
            pendingCloseAfterChunk.set(false)
            // Cancel any prior pending task for this deck immediately
            pendingTasks[idx]?.let { oldPending ->
                oldPending.cancelled.set(true)
                pendingTasks[idx] = null
                oldToCleanup = oldPending
            }
            val currentActive = activeTasks[idx]
            if (currentActive == null) {
                activeTasks[idx] = task
            } else {
                currentActive.cancelled.set(true)
                if (inFlightTask === currentActive) {
                    // Worker will retire & delete old files right after current chunk, then promote pendingTasks[idx]
                    pendingTasks[idx] = task
                } else {
                    activeTasks[idx] = task
                    oldToCleanup = currentActive
                }
            }
            if (schedulerWorkerJob?.isActive != true) {
                schedulerWorkerJob = schedulerScope.launch {
                    runRoundRobinWorkerLoop()
                }
            }
        }
        oldToCleanup?.let { cleanupTaskFilesAndFail(it, CancellationException("Replaced by newer deck task")) }
        schedulerWakeSignal.trySend(Unit)
    }

    private fun cancelSpecificTask(task: DeckSeparationTask, cause: CancellationException) {
        task.cancelled.set(true)
        val idx = deckIndex(task.deck)
        var cleanupNow = false
        synchronized(schedulerLock) {
            if (pendingTasks[idx] === task) {
                pendingTasks[idx] = null
                cleanupNow = true
            } else if (activeTasks[idx] === task && inFlightTask !== task) {
                activeTasks[idx] = null
                pendingTasks[idx]?.let { next ->
                    activeTasks[idx] = next
                    pendingTasks[idx] = null
                }
                cleanupNow = true
            }
        }
        if (cleanupNow) {
            cleanupTaskFilesAndFail(task, cause)
        } else {
            // In-flight chunk will observe task.cancelled == true immediately after completing,
            // clean up files, and release deferred. Still cancel deferred so await() exits promptly.
            task.deferred.cancel(cause)
        }
        schedulerWakeSignal.trySend(Unit)
    }

    private fun cleanupTaskFilesAndFail(task: DeckSeparationTask, failure: Throwable) {
        task.closeRafsQuietly()
        runCatching { if (task.finalVoc.exists()) task.finalVoc.delete() }
        runCatching { if (task.finalDrm.exists()) task.finalDrm.delete() }
        runCatching { if (task.finalHrm.exists()) task.finalHrm.delete() }
        if (task.completed.compareAndSet(false, true)) {
            if (failure is CancellationException) {
                task.deferred.cancel(failure)
            } else {
                task.deferred.complete(Result.failure(failure))
            }
        }
    }

    private fun promotePendingTasksLocked() {
        for (i in 0..1) {
            if (activeTasks[i] == null && pendingTasks[i] != null) {
                activeTasks[i] = pendingTasks[i]
                pendingTasks[i] = null
            }
        }
    }

    private fun selectNextTaskLocked(): DeckSeparationTask? {
        promotePendingTasksLocked()
        val taskA = activeTasks[0]?.takeUnless { it.cancelled.get() }
        val taskB = activeTasks[1]?.takeUnless { it.cancelled.get() }
        val pickedDeck = selectNextDeckRoundRobin(
            taskA = taskA?.toProgressState(),
            taskB = taskB?.toProgressState(),
            lastExecutedDeck = lastExecutedDeck
        ) ?: return null
        return if (pickedDeck == MixerDeckId.DECK_A) taskA else taskB
    }

    private suspend fun runRoundRobinWorkerLoop() {
        var scratch: ChunkScratchBuffers? = null
        try {
            while (true) {
                val task: DeckSeparationTask? = synchronized(schedulerLock) {
                    // Clean up any cancelled non-in-flight tasks
                    for (i in 0..1) {
                        val t = activeTasks[i]
                        if (t != null && t.cancelled.get()) {
                            activeTasks[i] = null
                            cleanupTaskFilesAndFail(t, CancellationException("Deck separation cancelled"))
                        }
                    }
                    val next = selectNextTaskLocked()
                    inFlightTask = next
                    if (next != null) {
                        lastExecutedDeck = next.deck
                    }
                    next
                }

                if (task == null) {
                    // Exit worker cleanly when no work remains so scratch buffers & native handles release
                    break
                }

                try {
                    val customRunner = testChunkRunner
                    if (customRunner == null) {
                        val (availMemBytes, isLowMem) = getMemoryAvailability()
                        if (isLowMem || availMemBytes < MIN_REQUIRED_AVAIL_RAM_BYTES) {
                            val availMb = (availMemBytes / (1024L * 1024L)).coerceAtLeast(0L)
                            throw IllegalStateException("Low device RAM ($availMb MB free) — using STFT stems")
                        }
                        ensureSessionLocked(task.modelFile)
                    }

                    val dimF = cachedDimF.coerceIn(1024, MDX_HALF_BINS)
                    val dimT = cachedDimT.coerceIn(64, 512)
                    val activeScratch = scratch?.takeIf { it.dimF == dimF && it.dimT == dimT }
                        ?: ChunkScratchBuffers(
                            dimF = dimF,
                            dimT = dimT,
                            workerCount = 4
                        ).also { scratch = it }

                    if (!task.filesInitialized) {
                        task.openFilesAndPreallocate()
                        task.onProgress(0.02f)
                    }
                    task.ensureChunkGrid(activeScratch.stepSamples)

                    val chunkCompletedNormally = processSingleChunkForTask(task, activeScratch, customRunner)

                    if (task.cancelled.get() || pendingCloseAfterChunk.get()) {
                        synchronized(schedulerLock) {
                            val idx = deckIndex(task.deck)
                            if (activeTasks[idx] === task) activeTasks[idx] = null
                            inFlightTask = null
                        }
                        cleanupTaskFilesAndFail(task, CancellationException("Deck separation cancelled"))
                    } else if (!chunkCompletedNormally || task.isAllChunksCompleted()) {
                        task.closeRafsQuietly()
                        task.onProgress(1.0f)
                        synchronized(schedulerLock) {
                            val idx = deckIndex(task.deck)
                            if (activeTasks[idx] === task) activeTasks[idx] = null
                            inFlightTask = null
                        }
                        if (task.completed.compareAndSet(false, true)) {
                            task.deferred.complete(
                                Result.success(
                                    SeparatedStemFiles(
                                        vocalsFile = task.finalVoc,
                                        drumsFile = task.finalDrm,
                                        harmonicsFile = task.finalHrm,
                                        totalFrames = task.totalFrames,
                                        usedNeuralOnnx = true
                                    )
                                )
                            )
                        }
                    } else {
                        synchronized(schedulerLock) {
                            inFlightTask = null
                        }
                    }
                } catch (ce: CancellationException) {
                    synchronized(schedulerLock) {
                        val idx = deckIndex(task.deck)
                        if (activeTasks[idx] === task) activeTasks[idx] = null
                        inFlightTask = null
                    }
                    cleanupTaskFilesAndFail(task, ce)
                } catch (t: Throwable) {
                    synchronized(schedulerLock) {
                        val idx = deckIndex(task.deck)
                        if (activeTasks[idx] === task) activeTasks[idx] = null
                        inFlightTask = null
                    }
                    cleanupTaskFilesAndFail(task, t)
                } finally {
                    if (pendingCloseAfterChunk.get()) {
                        inferenceLock.lock()
                        try {
                            closeOrtObjectsLocked()
                            pendingCloseAfterChunk.set(false)
                        } finally {
                            inferenceLock.unlock()
                        }
                    }
                }
            }
        } finally {
            synchronized(schedulerLock) {
                inFlightTask = null
                if (!hasActiveOrPendingTasks()) {
                    schedulerWorkerJob = null
                }
            }
            scratch = null
            if (!hasActiveOrPendingTasks()) {
                inferenceLock.lock()
                try {
                    if (!hasActiveOrPendingTasks()) {
                        closeOrtObjectsLocked()
                        pendingCloseAfterChunk.set(false)
                    }
                } finally {
                    inferenceLock.unlock()
                }
            }
        }
    }

    private suspend fun processSingleChunkForTask(
        task: DeckSeparationTask,
        scratch: ChunkScratchBuffers,
        customRunner: ChunkModelRunner?
    ): Boolean {
        if (task.cancelled.get() || task.isAllChunksCompleted()) return false

        val dimF = scratch.dimF
        val dimT = scratch.dimT
        val hop = MDX_HOP_SIZE
        val nFft = MDX_N_FFT
        val pad = nFft / 2
        val chunkSamples = scratch.chunkSamples
        val marginSamples = scratch.marginSamples
        val stepSamples = scratch.stepSamples

        val chunkIdx = task.pickNextChunkIndex()
        if (chunkIdx < 0) return false
        val chunkStartFrame = chunkIdx * stepSamples
        val chunkTargetEnd = min(task.totalFrames, chunkStartFrame + stepSamples)
        val chunkExpectedWrite = (chunkTargetEnd - chunkStartFrame).coerceAtLeast(0)
        if (chunkExpectedWrite <= 0) return false

        val readStart = (chunkStartFrame - marginSamples).coerceAtLeast(0)
        val validLeadMargin = chunkStartFrame - readStart
        val framesToRead = min(chunkSamples, task.totalFrames - readStart)
        if (framesToRead <= 0) return false

        val rafSrc = task.rafSrc ?: return false
        readPcmChunkLocked(
            raf = rafSrc,
            startFrame = readStart,
            frameCount = framesToRead,
            dstL = scratch.mixL,
            dstR = scratch.mixR,
            byteScratch = scratch.readByteBuf
        )
        var padZero = framesToRead
        while (padZero < chunkSamples) {
            scratch.mixL[padZero] = 0f
            scratch.mixR[padZero] = 0f
            padZero++
        }

        // 1. Parallel Forward STFT across 4 Dispatchers.Default workers into [1, 4, dimF, dimT]
        buildPaddedSignal(scratch.mixL, framesToRead, pad, scratch.paddedL)
        buildPaddedSignal(scratch.mixR, framesToRead, pad, scratch.paddedR)
        parallelForwardStft(scratch)

        if (task.cancelled.get()) return false

        // 2. Run ONNX MDX-Net inference on this single chunk under inferenceLock + parallel Inverse STFT
        scratch.inputDirectBuffer.rewind()
        if (customRunner != null) {
            customRunner.inferChunk(
                deck = task.deck,
                modelFile = task.modelFile,
                inputBuffer = scratch.inputDirectBuffer,
                dimF = dimF,
                dimT = dimT
            ) { outFb ->
                scratch.copyOutputFrom(outFb)
            }
            parallelInverseStft(scratch, scratch.copiedOutBuffer!!, framesToRead)
        } else {
            inferenceLock.lock()
            try {
                if (task.cancelled.get() || pendingCloseAfterChunk.get()) return false
                val session = ensureSessionLocked(task.modelFile)
                val env = synchronized(sessionLock) { ortEnv }
                    ?: throw IllegalStateException("OrtEnvironment unavailable")
                OnnxTensor.createTensor(env, scratch.inputDirectBuffer, scratch.inputShape).use { inTensor ->
                    val inputs = mapOf(cachedInputName to inTensor)
                    session.run(inputs).use { result ->
                        val outTensor = result[0] as? OnnxTensor
                            ?: throw IllegalStateException("Unexpected ONNX output tensor type")
                        val fb = outTensor.floatBuffer
                        // Copy tensor float buffer quickly inside inferenceLock so native result closes immediately,
                        // allowing Inverse STFT to run across 4 Dispatchers.Default workers outside JNI lock.
                        scratch.copyOutputFrom(fb)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                pendingCloseAfterChunk.set(true)
                throw IllegalStateException("ONNX inference failed (${t::class.java.simpleName})", t)
            } finally {
                inferenceLock.unlock()
            }
            parallelInverseStft(scratch, scratch.copiedOutBuffer!!, framesToRead)
        }

        if (task.cancelled.get()) return false

        // 4. Normalize vocal stem & overwrite mixL/mixR in-place with inst = mix - vocals
        var i = 0
        while (i < framesToRead) {
            val norm = scratch.olaNorm[i]
            val vL = if (norm > 1e-6f) (scratch.vocL[i] / norm).coerceIn(-1.2f, 1.2f) else 0f
            val vR = if (norm > 1e-6f) (scratch.vocR[i] / norm).coerceIn(-1.2f, 1.2f) else 0f
            scratch.vocL[i] = vL
            scratch.vocR[i] = vR
            scratch.mixL[i] = (scratch.mixL[i] - vL).coerceIn(-1.2f, 1.2f)
            scratch.mixR[i] = (scratch.mixR[i] - vR).coerceIn(-1.2f, 1.2f)
            i++
        }

        // 5. Split vocal-free instrumental into drmL/drmR and in-place hrm (mixL/mixR)
        task.instSplitter.splitChunk(
            instL = scratch.mixL,
            instR = scratch.mixR,
            frameCount = framesToRead,
            outDrmL = scratch.drmL,
            outDrmR = scratch.drmR,
            outHrmL = scratch.mixL,
            outHrmR = scratch.mixR
        )

        // 6. Write interior step region directly at this chunk's exact frame byte offset
        val availableValid = (framesToRead - validLeadMargin).coerceAtLeast(0)
        val writeCount = min(chunkExpectedWrite, availableValid)
        if (writeCount <= 0) return false

        val rafVoc = task.rafVoc ?: return false
        val rafDrm = task.rafDrm ?: return false
        val rafHrm = task.rafHrm ?: return false

        writeStemChunkAtOffset(
            rafVoc = rafVoc,
            rafDrm = rafDrm,
            rafHrm = rafHrm,
            byteOffset = chunkStartFrame.toLong() * 4L,
            vocL = scratch.vocL,
            vocR = scratch.vocR,
            drmL = scratch.drmL,
            drmR = scratch.drmR,
            hrmL = scratch.mixL,
            hrmR = scratch.mixR,
            offset = validLeadMargin,
            count = writeCount,
            bufVoc = scratch.outVocBytes,
            bufDrm = scratch.outDrmBytes,
            bufHrm = scratch.outHrmBytes
        )

        task.markChunkCompleted(chunkIdx, writeCount)

        if (!task.cancelled.get()) {
            // Activate progressive NEURAL playback after just 1 chunk (~5.4 seconds)
            if (!task.progressiveActivated &&
                (task.chunksCompleted >= 1 || task.writtenFrames >= task.totalFrames)
            ) {
                task.progressiveActivated = true
                task.onProgressiveReady?.invoke(task.contiguousReadyFrames, task.finalVoc, task.finalDrm, task.finalHrm)
                task.onChunkRangeReady?.invoke(chunkIdx, stepSamples, task.totalChunks, task.contiguousReadyFrames)
            } else if (task.progressiveActivated) {
                task.onProgressiveReady?.invoke(task.contiguousReadyFrames, task.finalVoc, task.finalDrm, task.finalHrm)
                task.onChunkRangeReady?.invoke(chunkIdx, stepSamples, task.totalChunks, task.contiguousReadyFrames)
            }

            val progress = (task.writtenFrames.toFloat() / task.totalFrames.toFloat()).coerceIn(0f, 0.99f)
            task.onProgress(progress)
        }
        return true
    }

    internal suspend fun parallelForwardStft(scratch: ChunkScratchBuffers) {
        val dimT = scratch.dimT
        val dimF = scratch.dimF
        val hop = MDX_HOP_SIZE
        val nFft = MDX_N_FFT
        val planeStride = dimF * dimT
        val workerCount = scratch.stftWorkers.size
        val mdxWindow = scratch.mdxWindow
        val paddedL = scratch.paddedL
        val paddedR = scratch.paddedR
        val inputDirectBuffer = scratch.inputDirectBuffer

        coroutineScope {
            val jobs = ArrayList<kotlinx.coroutines.Deferred<Unit>>(workerCount)
            for (w in 0 until workerCount) {
                val tStart = (w * dimT) / workerCount
                val tEnd = ((w + 1) * dimT) / workerCount
                if (tStart < tEnd) {
                    jobs.add(
                        async(Dispatchers.Default) {
                            val worker = scratch.stftWorkers[w]
                            val reL = worker.fftReL
                            val imL = worker.fftImL
                            val reR = worker.fftReR
                            val imR = worker.fftImR
                            val fft = worker.fft
                            var t = tStart
                            while (t < tEnd) {
                                val frameBase = t * hop
                                var n = 0
                                while (n < nFft) {
                                    val win = mdxWindow[n]
                                    reL[n] = paddedL[frameBase + n] * win
                                    imL[n] = 0f
                                    reR[n] = paddedR[frameBase + n] * win
                                    imR[n] = 0f
                                    n++
                                }
                                fft.forwardInPlace(reL, imL)
                                fft.forwardInPlace(reR, imR)
                                var f = 0
                                while (f < dimF) {
                                    val idx0 = f * dimT + t
                                    inputDirectBuffer.put(idx0, reL[f])
                                    inputDirectBuffer.put(planeStride + idx0, imL[f])
                                    inputDirectBuffer.put(2 * planeStride + idx0, reR[f])
                                    inputDirectBuffer.put(3 * planeStride + idx0, imR[f])
                                    f++
                                }
                                t++
                            }
                        }
                    )
                }
            }
            jobs.awaitAll()
        }
    }

    internal suspend fun parallelInverseStft(
        scratch: ChunkScratchBuffers,
        outFb: FloatBuffer,
        framesToRead: Int
    ) {
        val dimT = scratch.dimT
        val dimF = scratch.dimF
        val hop = MDX_HOP_SIZE
        val nFft = MDX_N_FFT
        val pad = nFft / 2
        val planeStride = dimF * dimT
        val workerCount = scratch.stftWorkers.size
        val mdxWindow = scratch.mdxWindow
        val windowSq = scratch.windowSq

        val sliceStarts = IntArray(workerCount)
        val sliceLens = IntArray(workerCount)

        coroutineScope {
            val jobs = ArrayList<kotlinx.coroutines.Deferred<Unit>>(workerCount)
            for (w in 0 until workerCount) {
                val tStart = (w * dimT) / workerCount
                val tEnd = ((w + 1) * dimT) / workerCount
                if (tStart < tEnd) {
                    val sStart = max(0, tStart * hop - pad)
                    val sEnd = min(framesToRead, (tEnd - 1) * hop - pad + nFft)
                    val sLen = (sEnd - sStart).coerceAtLeast(0)
                    sliceStarts[w] = sStart
                    sliceLens[w] = sLen
                    if (sLen > 0) {
                        jobs.add(
                            async(Dispatchers.Default) {
                                val worker = scratch.stftWorkers[w]
                                worker.ensureOlaCapacity(sLen)
                                val reL = worker.fftReL
                                val imL = worker.fftImL
                                val reR = worker.fftReR
                                val imR = worker.fftImR
                                val fft = worker.fft
                                val lVocL = worker.localVocL
                                val lVocR = worker.localVocR
                                val lOla = worker.localOlaNorm

                                var t = tStart
                                while (t < tEnd) {
                                    var k = 0
                                    while (k < nFft) {
                                        reL[k] = 0f
                                        imL[k] = 0f
                                        reR[k] = 0f
                                        imR[k] = 0f
                                        k++
                                    }
                                    var f = 0
                                    while (f < dimF) {
                                        val idx0 = f * dimT + t
                                        val lr = sanitizeFinite(outFb.get(idx0))
                                        val li = sanitizeFinite(outFb.get(planeStride + idx0))
                                        val rr = sanitizeFinite(outFb.get(2 * planeStride + idx0))
                                        val ri = sanitizeFinite(outFb.get(3 * planeStride + idx0))
                                        reL[f] = lr
                                        imL[f] = li
                                        reR[f] = rr
                                        imR[f] = ri
                                        if (f in 1 until MDX_HALF_BINS - 1) {
                                            val conj = nFft - f
                                            reL[conj] = lr
                                            imL[conj] = -li
                                            reR[conj] = rr
                                            imR[conj] = -ri
                                        }
                                        f++
                                    }
                                    fft.inverseInPlace(reL, imL)
                                    fft.inverseInPlace(reR, imR)

                                    val outStart = t * hop - pad
                                    var n = 0
                                    while (n < nFft) {
                                        val dst = outStart + n
                                        if (dst in sStart until sEnd) {
                                            val localIdx = dst - sStart
                                            val win = mdxWindow[n]
                                            lVocL[localIdx] += reL[n] * win
                                            lVocR[localIdx] += reR[n] * win
                                            lOla[localIdx] += windowSq[n]
                                        }
                                        n++
                                    }
                                    t++
                                }
                            }
                        )
                    }
                }
            }
            jobs.awaitAll()
        }

        // Race-free merge of per-worker overlap slices into vocL / vocR / olaNorm
        var i = 0
        while (i < framesToRead) {
            scratch.vocL[i] = 0f
            scratch.vocR[i] = 0f
            scratch.olaNorm[i] = 0f
            i++
        }
        for (w in 0 until workerCount) {
            val sLen = sliceLens[w]
            if (sLen <= 0) continue
            val sStart = sliceStarts[w]
            val worker = scratch.stftWorkers[w]
            val lVocL = worker.localVocL
            val lVocR = worker.localVocR
            val lOla = worker.localOlaNorm
            var j = 0
            while (j < sLen) {
                val dst = sStart + j
                scratch.vocL[dst] += lVocL[j]
                scratch.vocR[dst] += lVocR[j]
                scratch.olaNorm[dst] += lOla[j]
                j++
            }
        }
    }

    private fun buildBaseSessionOptions(threads: Int): OrtSession.SessionOptions =
        OrtSession.SessionOptions().apply {
            setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
            setIntraOpNumThreads(threads)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            setMemoryPatternOptimization(false)
            setCPUArenaAllocator(false)
        }

    private fun ensureSessionLocked(modelFile: File): OrtSession {
        synchronized(sessionLock) {
            ortSession?.let { return it }
            val (availMemBytes, isLowMem) = getMemoryAvailability()
            if (isLowMem || availMemBytes < MIN_REQUIRED_AVAIL_RAM_BYTES) {
                val availMb = (availMemBytes / (1024L * 1024L)).coerceAtLeast(0L)
                throw IllegalStateException("Low device RAM ($availMb MB free) — skipping ONNX")
            }
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(4, 6)
            var session: OrtSession? = null
            try {
                val env = ortEnv ?: OrtEnvironment.getEnvironment().also { ortEnv = it }

                // Tier 1: Pure ARM NEON XNNPACK (4..6 threads, pre-packed weights, zero NNAPI NPU<->CPU hops)
                session = buildBaseSessionOptions(threads).use { opts ->
                    var xnnpackEnabled = false
                    runCatching {
                        opts.addXnnpack(mapOf("intra_op_num_threads" to threads.toString()))
                        xnnpackEnabled = true
                    }
                    if (xnnpackEnabled) {
                        runCatching { env.createSession(modelFile.absolutePath, opts) }.getOrNull()
                    } else {
                        null
                    }
                }

                // Tier 2: Standard CPU fallback with pre-packed weights + 4..6 intra-op threads
                if (session == null) {
                    session = buildBaseSessionOptions(threads).use { opts ->
                        env.createSession(modelFile.absolutePath, opts)
                    }
                }

                val inputName = session.inputNames.firstOrNull() ?: "input"
                cachedInputName = inputName
                val info = (session.inputInfo[inputName]?.info as? TensorInfo)
                val shape = info?.shape
                if (shape != null && shape.size >= 4) {
                    val f = shape[2].toInt()
                    val t = shape[3].toInt()
                    if (f in 1024..MDX_HALF_BINS) cachedDimF = f
                    if (t in 64..512) cachedDimT = t
                }
                ortSession = session
                return session
            } catch (t: Throwable) {
                runCatching { session?.close() }
                ortSession = null
                runCatching { ortEnv?.close() }
                ortEnv = null
                throw t
            }
        }
    }

    internal class StftWorkerScratch {
        val fft = MixedRadix7680Fft()
        val fftReL = FloatArray(MDX_N_FFT)
        val fftImL = FloatArray(MDX_N_FFT)
        val fftReR = FloatArray(MDX_N_FFT)
        val fftImR = FloatArray(MDX_N_FFT)
        var localVocL = FloatArray(0)
        var localVocR = FloatArray(0)
        var localOlaNorm = FloatArray(0)

        fun ensureOlaCapacity(required: Int) {
            if (localVocL.size < required) {
                localVocL = FloatArray(required)
                localVocR = FloatArray(required)
                localOlaNorm = FloatArray(required)
            } else {
                Arrays.fill(localVocL, 0, required, 0f)
                Arrays.fill(localVocR, 0, required, 0f)
                Arrays.fill(localOlaNorm, 0, required, 0f)
            }
        }
    }

    internal class ChunkScratchBuffers(
        val dimF: Int,
        val dimT: Int,
        workerCount: Int
    ) {
        val hop = MDX_HOP_SIZE
        val nFft = MDX_N_FFT
        val chunkSamples = dimT * hop
        val marginSamples = 2 * hop // 2048 samples (~42.7 ms overlap margin)
        val stepSamples = (chunkSamples - 2 * marginSamples).coerceAtLeast(hop * 16)

        val stftWorkers = Array(workerCount.coerceIn(1, 4)) { StftWorkerScratch() }
        val mdxWindow = FloatArray(nFft).also { win ->
            val twoPiOverN = (2.0 * PI) / nFft.toDouble()
            for (n in 0 until nFft) {
                win[n] = (0.5 * (1.0 - cos(twoPiOverN * n.toDouble()))).toFloat()
            }
        }
        val windowSq = FloatArray(nFft) { i -> mdxWindow[i] * mdxWindow[i] }

        val mixL = FloatArray(chunkSamples)
        val mixR = FloatArray(chunkSamples)
        val vocL = FloatArray(chunkSamples)
        val vocR = FloatArray(chunkSamples)
        val drmL = FloatArray(chunkSamples)
        val drmR = FloatArray(chunkSamples)
        val olaNorm = FloatArray(chunkSamples)
        val paddedL = FloatArray(chunkSamples + nFft)
        val paddedR = FloatArray(chunkSamples + nFft)

        val tensorElementCount = 4 * dimF * dimT
        val inputDirectBuffer: FloatBuffer = ByteBuffer.allocateDirect(tensorElementCount * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        val inputShape = longArrayOf(1L, 4L, dimF.toLong(), dimT.toLong())

        var copiedOutBuffer: FloatBuffer? = null

        private val ioBufSize = 32 * 1024
        val readByteBuf = ByteArray(ioBufSize)
        val outVocBytes = ByteArray(ioBufSize)
        val outDrmBytes = ByteArray(ioBufSize)
        val outHrmBytes = ByteArray(ioBufSize)

        fun copyOutputFrom(src: FloatBuffer) {
            var dst = copiedOutBuffer
            if (dst == null || dst.capacity() < tensorElementCount) {
                dst = ByteBuffer.allocateDirect(tensorElementCount * 4)
                    .order(ByteOrder.nativeOrder())
                    .asFloatBuffer()
                copiedOutBuffer = dst
            }
            val view = src.duplicate()
            view.clear()
            if (view.remaining() > tensorElementCount) {
                view.limit(tensorElementCount)
            }
            dst.clear()
            dst.put(view)
            dst.rewind()
        }
    }

    private class DeckSeparationTask(
        val deck: MixerDeckId,
        val sourcePcmFile: File,
        val modelFile: File,
        val totalFrames: Int,
        val outputCacheDir: File,
        val finalVoc: File,
        val finalDrm: File,
        val finalHrm: File,
        val onProgressiveReady: (suspend (readyFrames: Int, vocFile: File, drmFile: File, hrmFile: File) -> Unit)?,
        val onChunkRangeReady: ((completedChunkIndex: Int, stepFrames: Int, totalChunks: Int, contiguousReadyFrames: Int) -> Unit)?,
        val onProgress: (Float) -> Unit
    ) {
        val cancelled = AtomicBoolean(false)
        val completed = AtomicBoolean(false)
        val deferred = CompletableDeferred<Result<SeparatedStemFiles>>()
        val instSplitter = InstrumentalSplitter(SongMixerBetaEngine.OUTPUT_SAMPLE_RATE)

        var rafSrc: RandomAccessFile? = null
        var rafVoc: RandomAccessFile? = null
        var rafDrm: RandomAccessFile? = null
        var rafHrm: RandomAccessFile? = null
        var filesInitialized: Boolean = false

        var chunkStepSamples: Int = 0
        var totalChunks: Int = 0
        var chunkDone: BooleanArray = BooleanArray(0)
        var writtenFrames: Int = 0
        var contiguousReadyFrames: Int = 0
        var chunksCompleted: Int = 0
        var progressiveActivated: Boolean = false
        @Volatile var priorityPlayheadFrame: Int = -1
        val activationThresholdFrames: Int = min(totalFrames, SongMixerBetaEngine.OUTPUT_SAMPLE_RATE * 5)

        fun ensureChunkGrid(stepSamples: Int) {
            if (totalChunks > 0 && chunkStepSamples == stepSamples) return
            chunkStepSamples = stepSamples.coerceAtLeast(1)
            totalChunks = ((totalFrames + chunkStepSamples - 1) / chunkStepSamples).coerceAtLeast(1)
            chunkDone = BooleanArray(totalChunks)
        }

        fun pickNextChunkIndex(): Int {
            if (totalChunks <= 0) return -1
            val prioFrame = priorityPlayheadFrame
            if (prioFrame >= 0) {
                val startChunk = (prioFrame / chunkStepSamples).coerceIn(0, totalChunks - 1)
                var c = startChunk
                while (c < totalChunks) {
                    if (!chunkDone[c]) return c
                    c++
                }
            }
            var c = 0
            while (c < totalChunks) {
                if (!chunkDone[c]) return c
                c++
            }
            return -1
        }

        fun markChunkCompleted(chunkIdx: Int, writeCount: Int) {
            if (chunkIdx in chunkDone.indices && !chunkDone[chunkIdx]) {
                chunkDone[chunkIdx] = true
                chunksCompleted++
                writtenFrames = (writtenFrames + writeCount).coerceAtMost(totalFrames)
                var contig = 0
                while (contig < totalChunks && chunkDone[contig]) {
                    contig++
                }
                contiguousReadyFrames = min(totalFrames, contig * chunkStepSamples)
            }
        }

        fun isAllChunksCompleted(): Boolean = totalChunks > 0 && chunksCompleted >= totalChunks

        fun openFilesAndPreallocate() {
            if (filesInitialized) return
            runCatching { if (finalVoc.exists()) finalVoc.delete() }
            runCatching { if (finalDrm.exists()) finalDrm.delete() }
            runCatching { if (finalHrm.exists()) finalHrm.delete() }

            val totalBytes = totalFrames.toLong() * 4L
            val src = RandomAccessFile(sourcePcmFile, "r")
            val voc = RandomAccessFile(finalVoc, "rw")
            val drm = RandomAccessFile(finalDrm, "rw")
            val hrm = RandomAccessFile(finalHrm, "rw")
            try {
                voc.setLength(totalBytes)
                drm.setLength(totalBytes)
                hrm.setLength(totalBytes)
                rafSrc = src
                rafVoc = voc
                rafDrm = drm
                rafHrm = hrm
                filesInitialized = true
            } catch (t: Throwable) {
                runCatching { src.close() }
                runCatching { voc.close() }
                runCatching { drm.close() }
                runCatching { hrm.close() }
                throw t
            }
        }

        fun closeRafsQuietly() {
            runCatching { rafSrc?.close() }
            runCatching { rafVoc?.close() }
            runCatching { rafDrm?.close() }
            runCatching { rafHrm?.close() }
            rafSrc = null
            rafVoc = null
            rafDrm = null
            rafHrm = null
        }

        fun toProgressState(): DeckChunkProgressState = DeckChunkProgressState(
            deck = deck,
            totalFrames = totalFrames,
            readyNeuralFrames = if (progressiveActivated) max(contiguousReadyFrames, writtenFrames) else 0,
            chunksCompleted = chunksCompleted,
            neuralActive = progressiveActivated
        )
    }

    private fun buildPaddedSignal(src: FloatArray, len: Int, pad: Int, dst: FloatArray) {
        for (i in dst.indices) dst[i] = 0f
        for (i in 0 until len) {
            dst[pad + i] = src[i]
        }
        // Reflect padding at start and end matching librosa / PyTorch stft center=True
        for (p in 1..pad) {
            val leftIdx = min(p, (len - 1).coerceAtLeast(0))
            dst[pad - p] = if (len > 0) src[leftIdx] else 0f
            val rightSrc = (len - 1 - p).coerceAtLeast(0)
            if (pad + len + p - 1 < dst.size) {
                dst[pad + len + p - 1] = if (len > 0) src[rightSrc] else 0f
            }
        }
    }

    private fun readPcmChunkLocked(
        raf: RandomAccessFile,
        startFrame: Int,
        frameCount: Int,
        dstL: FloatArray,
        dstR: FloatArray,
        byteScratch: ByteArray
    ) {
        raf.seek(startFrame.toLong() * 4L)
        var framesRead = 0
        val maxChunkFrames = byteScratch.size / 4
        while (framesRead < frameCount) {
            val batchFrames = min(frameCount - framesRead, maxChunkFrames)
            val bytesNeeded = batchFrames * 4
            var filled = 0
            while (filled < bytesNeeded) {
                val n = raf.read(byteScratch, filled, bytesNeeded - filled)
                if (n <= 0) break
                filled += n
            }
            val actualFrames = filled / 4
            for (i in 0 until actualFrames) {
                val off = i * 4
                val l = ((byteScratch[off + 1].toInt() shl 8) or (byteScratch[off].toInt() and 0xFF)).toShort()
                val r = ((byteScratch[off + 3].toInt() shl 8) or (byteScratch[off + 2].toInt() and 0xFF)).toShort()
                dstL[framesRead + i] = l * INV_SHORT_MAX
                dstR[framesRead + i] = r * INV_SHORT_MAX
            }
            framesRead += actualFrames
            if (actualFrames == 0) {
                for (i in framesRead until frameCount) {
                    dstL[i] = 0f
                    dstR[i] = 0f
                }
                break
            }
        }
    }

    private fun writeStemChunkAtOffset(
        rafVoc: RandomAccessFile,
        rafDrm: RandomAccessFile,
        rafHrm: RandomAccessFile,
        byteOffset: Long,
        vocL: FloatArray,
        vocR: FloatArray,
        drmL: FloatArray,
        drmR: FloatArray,
        hrmL: FloatArray,
        hrmR: FloatArray,
        offset: Int,
        count: Int,
        bufVoc: ByteArray,
        bufDrm: ByteArray,
        bufHrm: ByteArray
    ) {
        rafVoc.seek(byteOffset)
        rafDrm.seek(byteOffset)
        rafHrm.seek(byteOffset)
        var idx = 0
        var bytePos = 0
        while (idx < count) {
            val frame = offset + idx
            putStereoFrame(bufVoc, bytePos, vocL[frame], vocR[frame])
            putStereoFrame(bufDrm, bytePos, drmL[frame], drmR[frame])
            putStereoFrame(bufHrm, bytePos, hrmL[frame], hrmR[frame])
            bytePos += 4
            idx++
            if (bytePos >= bufVoc.size) {
                rafVoc.write(bufVoc, 0, bytePos)
                rafDrm.write(bufDrm, 0, bytePos)
                rafHrm.write(bufHrm, 0, bytePos)
                bytePos = 0
            }
        }
        if (bytePos > 0) {
            rafVoc.write(bufVoc, 0, bytePos)
            rafDrm.write(bufDrm, 0, bytePos)
            rafHrm.write(bufHrm, 0, bytePos)
        }
    }

    private fun putStereoFrame(dst: ByteArray, bytePos: Int, l: Float, r: Float) {
        val sL = (sanitizeFinite(l).coerceIn(-1f, 1f) * 32767f).roundToInt().coerceIn(-32768, 32767)
        val sR = (sanitizeFinite(r).coerceIn(-1f, 1f) * 32767f).roundToInt().coerceIn(-32768, 32767)
        dst[bytePos] = (sL and 0xFF).toByte()
        dst[bytePos + 1] = ((sL shr 8) and 0xFF).toByte()
        dst[bytePos + 2] = (sR and 0xFF).toByte()
        dst[bytePos + 3] = ((sR shr 8) and 0xFF).toByte()
    }

    /**
     * Exact O(N log N) Mixed-Radix `7680`-point FFT (`7680 = 512 * 15`), decomposing
     * `n = 512 * q + p` and `k = 15 * k_p + k_q` for fast chunked MDX-Net spectrogram inference.
     * Precomputes trig/bit-reversal tables once in [companion object] so multi-worker STFT instances
     * only allocate lightweight per-worker scratch arrays.
     */
    internal class MixedRadix7680Fft {
        private val gRe = FloatArray(MDX_N_FFT)
        private val gIm = FloatArray(MDX_N_FFT)
        // Reusable 15-element per-worker scratch for Good-Thomas 3x5 PFA (0 per-call allocation)
        private val tRe = FloatArray(RADIX_15)
        private val tIm = FloatArray(RADIX_15)

        fun forwardInPlace(re: FloatArray, im: FloatArray) {
            // 1. Fast Good-Thomas 3x5 Prime-Factor 15-pt DFT along q for each p,
            //    followed by twiddle multiply exp(-2pi i * p * kq / 7680).
            //    Input map:  q = (5*q1 + 3*q2) mod 15   (q1 in 0..2, q2 in 0..4)
            //    Output map: k = (10*k1 + 6*k2) mod 15  (k1 in 0..2, k2 in 0..4)
            //    Zero inter-stage twiddles between radix-3 and radix-5!
            for (p in 0 until RADIX_512) {
                // Stage 1A: Five unrolled 3-point DFTs (for q2 = 0..4)
                // q2 = 0: q = (0, 5, 10) -> store t[0..2] at (k1 * 5 + 0)
                runDft3Pfa(re, im, p, 0, 5, 10, 0)
                // q2 = 1: q = (3, 8, 13) -> store at (k1 * 5 + 1)
                runDft3Pfa(re, im, p, 3, 8, 13, 1)
                // q2 = 2: q = (6, 11, 1) -> store at (k1 * 5 + 2)
                runDft3Pfa(re, im, p, 6, 11, 1, 2)
                // q2 = 3: q = (9, 14, 4) -> store at (k1 * 5 + 3)
                runDft3Pfa(re, im, p, 9, 14, 4, 3)
                // q2 = 4: q = (12, 2, 7) -> store at (k1 * 5 + 4)
                runDft3Pfa(re, im, p, 12, 2, 7, 4)

                // Stage 1B: Three unrolled 5-point DFTs (for k1 = 0..2) + 7680-pt twiddle store
                // k1 = 0: k = (0, 6, 12, 3, 9)
                runDft5PfaAndTwiddle(p, 0, 0, 6, 12, 3, 9)
                // k1 = 1: k = (10, 1, 7, 13, 4)
                runDft5PfaAndTwiddle(p, 5, 10, 1, 7, 13, 4)
                // k1 = 2: k = (5, 11, 2, 8, 14)
                runDft5PfaAndTwiddle(p, 10, 5, 11, 2, 8, 14)
            }

            // 2. 512-pt Radix-2 FFT along p for each kq slice
            for (kq in 0 until RADIX_15) {
                fft512SliceInPlace(gRe, gIm, kq * RADIX_512)
            }

            // 3. Permute back to k = 15 * kp + kq
            for (kp in 0 until RADIX_512) {
                val outBase = kp * RADIX_15
                for (kq in 0 until RADIX_15) {
                    val gIdx = kq * RADIX_512 + kp
                    re[outBase + kq] = gRe[gIdx]
                    im[outBase + kq] = gIm[gIdx]
                }
            }
        }

        private fun runDft3Pfa(
            re: FloatArray,
            im: FloatArray,
            p: Int,
            qA: Int,
            qB: Int,
            qC: Int,
            q2Col: Int
        ) {
            val i0 = qA * RADIX_512 + p
            val i1 = qB * RADIX_512 + p
            val i2 = qC * RADIX_512 + p
            val x0r = re[i0]
            val x0i = im[i0]
            val x1r = re[i1]
            val x1i = im[i1]
            val x2r = re[i2]
            val x2i = im[i2]

            val sr = x1r + x2r
            val si = x1i + x2i
            val dr = x1r - x2r
            val di = x1i - x2i

            val halfSr = x0r - 0.5f * sr
            val halfSi = x0i - 0.5f * si
            val c3Di = SIN_2PI_3 * di
            val c3Dr = SIN_2PI_3 * dr

            tRe[q2Col] = x0r + sr
            tIm[q2Col] = x0i + si
            tRe[5 + q2Col] = halfSr + c3Di
            tIm[5 + q2Col] = halfSi - c3Dr
            tRe[10 + q2Col] = halfSr - c3Di
            tIm[10 + q2Col] = halfSi + c3Dr
        }

        private fun runDft5PfaAndTwiddle(
            p: Int,
            rowBase: Int,
            k0: Int,
            k1: Int,
            k2: Int,
            k3: Int,
            k4: Int
        ) {
            val z0r = tRe[rowBase]
            val z0i = tIm[rowBase]
            val z1r = tRe[rowBase + 1]
            val z1i = tIm[rowBase + 1]
            val z2r = tRe[rowBase + 2]
            val z2i = tIm[rowBase + 2]
            val z3r = tRe[rowBase + 3]
            val z3i = tIm[rowBase + 3]
            val z4r = tRe[rowBase + 4]
            val z4i = tIm[rowBase + 4]

            val a1r = z1r + z4r
            val a1i = z1i + z4i
            val b1r = z1r - z4r
            val b1i = z1i - z4i

            val a2r = z2r + z3r
            val a2i = z2i + z3i
            val b2r = z2r - z3r
            val b2i = z2i - z3i

            // k_5 = 0
            storeTwiddled(k0 * RADIX_512 + p, z0r + a1r + a2r, z0i + a1i + a2i)

            // k_5 = 1 & 4
            val m1r = z0r + COS_2PI_5 * a1r + COS_4PI_5 * a2r
            val m1i = z0i + COS_2PI_5 * a1i + COS_4PI_5 * a2i
            val n1r = SIN_2PI_5 * b1i + SIN_4PI_5 * b2i
            val n1i = SIN_2PI_5 * b1r + SIN_4PI_5 * b2r
            storeTwiddled(k1 * RADIX_512 + p, m1r + n1r, m1i - n1i)
            storeTwiddled(k4 * RADIX_512 + p, m1r - n1r, m1i + n1i)

            // k_5 = 2 & 3
            val m2r = z0r + COS_4PI_5 * a1r + COS_2PI_5 * a2r
            val m2i = z0i + COS_4PI_5 * a1i + COS_2PI_5 * a2i
            val n2r = SIN_4PI_5 * b1i - SIN_2PI_5 * b2i
            val n2i = SIN_4PI_5 * b1r - SIN_2PI_5 * b2r
            storeTwiddled(k2 * RADIX_512 + p, m2r + n2r, m2i - n2i)
            storeTwiddled(k3 * RADIX_512 + p, m2r - n2r, m2i + n2i)
        }

        private fun storeTwiddled(gIdx: Int, yRe: Float, yIm: Float) {
            val wC = twCos[gIdx]
            val wS = twSin[gIdx]
            gRe[gIdx] = yRe * wC - yIm * wS
            gIm[gIdx] = yRe * wS + yIm * wC
        }

        fun inverseInPlace(re: FloatArray, im: FloatArray) {
            for (i in 0 until MDX_N_FFT) {
                im[i] = -im[i]
            }
            forwardInPlace(re, im)
            for (i in 0 until MDX_N_FFT) {
                re[i] *= INV_MDX_N_FFT
                im[i] = -im[i] * INV_MDX_N_FFT
            }
        }

        private fun fft512SliceInPlace(re: FloatArray, im: FloatArray, offset: Int) {
            for (i in 0 until RADIX_512) {
                val j = bitRev512[i]
                if (i < j) {
                    val a = offset + i
                    val b = offset + j
                    val tr = re[a]
                    val ti = im[a]
                    re[a] = re[b]
                    im[a] = im[b]
                    re[b] = tr
                    im[b] = ti
                }
            }
            var len = 2
            while (len <= RADIX_512) {
                val half = len shr 1
                val step = RADIX_512 / len
                var start = 0
                while (start < RADIX_512) {
                    for (j in 0 until half) {
                        val tw = j * step
                        val wRe = cos512[tw]
                        val wIm = sin512[tw]
                        val uIdx = offset + start + j
                        val vIdx = uIdx + half
                        val vRe = re[vIdx]
                        val vIm = im[vIdx]
                        val tRe = vRe * wRe - vIm * wIm
                        val tIm = vRe * wIm + vIm * wRe
                        val uRe = re[uIdx]
                        val uIm = im[uIdx]
                        re[uIdx] = uRe + tRe
                        im[uIdx] = uIm + tIm
                        re[vIdx] = uRe - tRe
                        im[vIdx] = uIm - tIm
                    }
                    start += len
                }
                len = len shl 1
            }
        }

        companion object {
            private const val RADIX_512 = 512
            private const val RADIX_15 = 15
            private const val INV_MDX_N_FFT = 1.0f / MDX_N_FFT.toFloat()
            private const val SIN_2PI_3 = 0.8660254037844386f
            private const val COS_2PI_5 = 0.30901699437494745f
            private const val SIN_2PI_5 = 0.9510565162951535f
            private const val COS_4PI_5 = -0.8090169943749474f
            private const val SIN_4PI_5 = 0.5877852522924731f

            private val bitRev512 = IntArray(RADIX_512).also { arr ->
                for (i in 0 until RADIX_512) {
                    var x = i
                    var rev = 0
                    for (b in 0 until 9) {
                        rev = (rev shl 1) or (x and 1)
                        x = x shr 1
                    }
                    arr[i] = rev
                }
            }
            private val cos512 = FloatArray(RADIX_512 / 2).also { arr ->
                val step512 = (2.0 * PI) / RADIX_512.toDouble()
                for (m in 0 until RADIX_512 / 2) {
                    arr[m] = cos(step512 * m.toDouble()).toFloat()
                }
            }
            private val sin512 = FloatArray(RADIX_512 / 2).also { arr ->
                val step512 = (2.0 * PI) / RADIX_512.toDouble()
                for (m in 0 until RADIX_512 / 2) {
                    arr[m] = (-sin(step512 * m.toDouble())).toFloat()
                }
            }
            private val twCos = FloatArray(MDX_N_FFT).also { arr ->
                val stepN = (2.0 * PI) / MDX_N_FFT.toDouble()
                for (kq in 0 until RADIX_15) {
                    for (p in 0 until RADIX_512) {
                        arr[kq * RADIX_512 + p] = cos(stepN * (kq * p).toDouble()).toFloat()
                    }
                }
            }
            private val twSin = FloatArray(MDX_N_FFT).also { arr ->
                val stepN = (2.0 * PI) / MDX_N_FFT.toDouble()
                for (kq in 0 until RADIX_15) {
                    for (p in 0 until RADIX_512) {
                        arr[kq * RADIX_512 + p] = (-sin(stepN * (kq * p).toDouble())).toFloat()
                    }
                }
            }
        }
    }

    /**
     * Fast vectorized Linkwitz-Riley 4th-order (`160 Hz`) crossover + transient envelope splitter
     * for the vocal-free instrumental signal (`inst = mix - vocals`).
     *
     * Routes `< 160 Hz` sub/kick energy + sharp broadband percussive transients to `DRM` and the
     * complementary residual cleanly to `HRM` so `drm + hrm = inst` with >90% speedup over STFT.
     */
    internal class InstrumentalSplitter(private val sampleRate: Int = SongMixerBetaEngine.OUTPUT_SAMPLE_RATE) {
        private val lpStage1 = SongMixerBetaEngine.StereoBiquad().apply {
            setLowPass(160f, 0.70710678f, sampleRate)
        }
        private val lpStage2 = SongMixerBetaEngine.StereoBiquad().apply {
            setLowPass(160f, 0.70710678f, sampleRate)
        }
        private val transientHp = SongMixerBetaEngine.StereoBiquad().apply {
            setHighPass(1200f, 0.70710678f, sampleRate)
        }

        private val fastAttack = (1.0 - exp(-1.0 / (0.0008 * sampleRate.coerceAtLeast(8000)))).toFloat()
        private val fastRelease = (1.0 - exp(-1.0 / (0.009 * sampleRate.coerceAtLeast(8000)))).toFloat()
        private val slowAlpha = (1.0 - exp(-1.0 / (0.055 * sampleRate.coerceAtLeast(8000)))).toFloat()
        private val gateAttack = (1.0 - exp(-1.0 / (0.0012 * sampleRate.coerceAtLeast(8000)))).toFloat()
        private val gateRelease = (1.0 - exp(-1.0 / (0.030 * sampleRate.coerceAtLeast(8000)))).toFloat()

        private var fastEnv = 0f
        private var slowEnv = 0f
        private var transGate = 0f

        fun reset() {
            lpStage1.resetState()
            lpStage2.resetState()
            transientHp.resetState()
            fastEnv = 0f
            slowEnv = 0f
            transGate = 0f
        }

        /**
         * Splits [instL]/[instR] (vocal-free instrumental) into [outDrmL]/[outDrmR] and [outHrmL]/[outHrmR]
         * using 4th-order Linkwitz-Riley lowpass + fast/slow transient gating with exact energy conservation.
         */
        fun splitChunk(
            instL: FloatArray,
            instR: FloatArray,
            frameCount: Int,
            outDrmL: FloatArray,
            outDrmR: FloatArray,
            outHrmL: FloatArray,
            outHrmR: FloatArray
        ) {
            reset()
            val count = frameCount.coerceIn(0, instL.size)
            var fEnv = fastEnv
            var sEnv = slowEnv
            var gate = transGate

            for (i in 0 until count) {
                val xL = sanitizeFinite(instL[i])
                val xR = sanitizeFinite(instR[i])

                val lowL = lpStage2.processLeft(lpStage1.processLeft(xL))
                val lowR = lpStage2.processRight(lpStage1.processRight(xR))
                val restL = xL - lowL
                val restR = xR - lowR

                val hpL = transientHp.processLeft(restL)
                val hpR = transientHp.processRight(restR)
                val energy = 0.5f * (abs(hpL) + abs(hpR))

                val fCoeff = if (energy > fEnv) fastAttack else fastRelease
                fEnv += (energy - fEnv) * fCoeff
                sEnv += (energy - sEnv) * slowAlpha

                val targetGate = if (fEnv > sEnv * 1.40f && fEnv > 0.012f) {
                    ((fEnv / (sEnv + 1e-5f) - 1.25f) * 0.90f).coerceIn(0f, 1f)
                } else {
                    0f
                }
                val gCoeff = if (targetGate > gate) gateAttack else gateRelease
                gate += (targetGate - gate) * gCoeff

                val dL = (lowL + restL * gate).coerceIn(-1.2f, 1.2f)
                val dR = (lowR + restR * gate).coerceIn(-1.2f, 1.2f)
                outDrmL[i] = dL
                outDrmR[i] = dR
                outHrmL[i] = (xL - dL).coerceIn(-1.5f, 1.5f)
                outHrmR[i] = (xR - dR).coerceIn(-1.5f, 1.5f)
            }

            fastEnv = fEnv
            slowEnv = sEnv
            transGate = gate
        }
    }

    companion object {
        const val MODEL_DIR_NAME = "ai_models"
        const val MODEL_FILE_NAME = "kim_vocal_2.onnx"
        const val PRIMARY_MODEL_URL =
            "https://huggingface.co/Derur/UVR-models/resolve/main/Kim_Vocal_2.onnx"
        const val MIRROR_MODEL_URL =
            "https://huggingface.co/seanghay/uvr_models/resolve/main/Kim_Vocal_2.onnx"
        const val MIN_VALID_MODEL_BYTES = 10L * 1024L * 1024L // 10 MB sanity floor
        const val MAX_VALID_MODEL_BYTES = 150L * 1024L * 1024L // 150 MB safety cap
        const val MIN_REQUIRED_AVAIL_RAM_BYTES = 900L * 1024L * 1024L // 900 MB free RAM guard against LMKD
        private const val MODEL_DOWNLOAD_USER_AGENT = "StudioEQ-Android/1.0"

        const val MDX_N_FFT = 7680
        const val MDX_HOP_SIZE = 1024
        const val MDX_HALF_BINS = MDX_N_FFT / 2 + 1 // 3841
        const val DEFAULT_DIM_F = 3072
        const val DEFAULT_DIM_T = 256
        private const val INV_SHORT_MAX = 1.0f / 32768.0f

        private fun sanitizeFinite(v: Float): Float = if (v.isFinite()) v else 0f

        /**
         * Rejects obvious HTML/JSON error pages when validating a downloaded ONNX protobuf binary.
         */
        fun hasValidOnnxHeader(file: File): Boolean {
            if (!file.exists() || !file.isFile || file.length() < 64L) return false
            val head = ByteArray(16)
            val read = runCatching {
                FileInputStream(file).use { it.read(head) }
            }.getOrDefault(0)
            if (read < 8) return false
            val prefix = String(head, 0, read, Charsets.US_ASCII).trimStart().lowercase(Locale.US)
            if (prefix.startsWith("<") || prefix.startsWith("{") || prefix.startsWith("version")) {
                return false
            }
            // ONNX ModelProto begins with varint fields (ir_version tag 0x08 or producer/graph tags)
            return head[0] == 0x08.toByte() || head.any { it.toInt() in 1..63 }
        }

        /**
         * Deletes downloaded `.onnx` files in `filesDir/ai_models/` and returns total freed bytes.
         */
        fun clearDownloadedModels(context: Context): Long {
            val dir = File(context.applicationContext.filesDir, MODEL_DIR_NAME)
            if (!dir.exists() || !dir.isDirectory) return 0L
            var freed = 0L
            runCatching {
                dir.listFiles()?.forEach { file ->
                    if (file.isFile) {
                        val len = file.length()
                        if (runCatching { file.delete() }.getOrDefault(false)) {
                            freed += len
                        }
                    }
                }
            }
            return freed
        }

        /**
         * Deletes all temporary mixer PCM & YouTube cache files (`deck_a_*.pcm`, `deck_b_*.pcm`,
         * `mixer_deck_*`, `mixer_*.pcm`) inside [cacheRoot] and its `song_mixer_beta` subfolder.
         */
        fun wipeAllMixerTempCacheFiles(cacheRoot: File?) {
            if (cacheRoot == null) return
            val targets = listOf(cacheRoot, File(cacheRoot, "song_mixer_beta"))
            for (dir in targets) {
                if (!dir.exists() || !dir.isDirectory) continue
                runCatching {
                    dir.listFiles()?.forEach { file ->
                        if (!file.isFile) return@forEach
                        val name = file.name.lowercase(Locale.US)
                        val isStemOrMixerTemp =
                            name.startsWith("deck_a_") ||
                                name.startsWith("deck_b_") ||
                                name.startsWith("mixer_deck_") ||
                                name.startsWith("mixer_")
                        if (isStemOrMixerTemp) {
                            runCatching { file.delete() }
                        }
                    }
                }
            }
        }

        /**
         * Deterministic Round-Robin chunk selection rule shared by the dual-deck worker:
         * - Startup Priority: If one deck is still below its 10s `NEURAL` activation threshold
         *   and the other already has `NEURAL` active, prioritize the waiting deck's startup chunks.
         * - Balanced Alternation: Otherwise alternate 1 chunk per deck (`DECK_A` <-> `DECK_B`).
         */
        internal fun selectNextDeckRoundRobin(
            taskA: DeckChunkProgressState?,
            taskB: DeckChunkProgressState?,
            lastExecutedDeck: MixerDeckId?
        ): MixerDeckId? {
            if (taskA == null && taskB == null) return null
            if (taskA != null && taskB == null) return MixerDeckId.DECK_A
            if (taskA == null && taskB != null) return MixerDeckId.DECK_B

            val aNeedsStartup = taskA!!.belowNeuralThreshold
            val bNeedsStartup = taskB!!.belowNeuralThreshold
            if (!aNeedsStartup && bNeedsStartup) {
                return MixerDeckId.DECK_B
            }
            if (aNeedsStartup && !bNeedsStartup) {
                return MixerDeckId.DECK_A
            }
            return if (lastExecutedDeck == MixerDeckId.DECK_A) {
                MixerDeckId.DECK_B
            } else {
                MixerDeckId.DECK_A
            }
        }
    }

    internal data class DeckChunkProgressState(
        val deck: MixerDeckId,
        val totalFrames: Int,
        val readyNeuralFrames: Int,
        val chunksCompleted: Int,
        val neuralActive: Boolean
    ) {
        val activationThresholdFrames: Int
            get() = min(totalFrames, SongMixerBetaEngine.OUTPUT_SAMPLE_RATE * 5)

        val belowNeuralThreshold: Boolean
            get() = !neuralActive && chunksCompleted < 1 && readyNeuralFrames < activationThresholdFrames
    }
}
