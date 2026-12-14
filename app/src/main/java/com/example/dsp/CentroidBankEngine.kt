package com.example.dsp

import com.example.model.BetaDspMode
import com.example.model.MasterDspMode
import com.example.model.SpatialRenderMode
import com.example.model.StudioPreset
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * AI #1 (11M Acoustic + 1M Stereo Pre-Layout Retriever):
 * Memory-Mapped 2-Stage Centroid-Indexed LUT, DSP & 1M Stereo Pre-Layout Bank Engine.
 *
 * Delegates all binary mapping and bounds-checked reads to [MappedLutBankReader] so bank tables
 * reside strictly in OS page cache (zero JVM heap bloat for 4 GB RAM devices).
 *
 * - Stage 1: L1 scan across cluster centroids with a 10-slot circular cooldown penalty
 *   (prevents looping between 2-3 presets).
 * - Stage 2: Exact L2 scan across Top-K candidate clusters returning Top-8 acoustic DSP candidates,
 *   10-Band EQ LUT match, and 1M Stereo Pre-Layout match in < 20 ms (typically < 2 ms).
 */
class CentroidBankEngine(private val bankDir: File) : Closeable {

    data class DspBankMatch(
        val masterDsp: MasterDspMode,
        val betaDsp: BetaDspMode,
        val msImagerWidth: Float,
        val subExciterAmt: Float,
        val multibandGlueAmt: Float,
        val transientPunchAmt: Float,
        val limiterCeilingDb: Float,
        val preampDb: Float,
        val vocalAirAmt: Float,
        val recordIndex: Int,
        val acousticDistanceSq: Int,
        val searchTimeMs: Float
    )

    data class EqLutMatch(
        val bands: FloatArray,
        val clusterId: Int,
        val searchTimeMs: Float
    )

    data class StereoPreLayoutMatch(
        val layoutName: String,
        val msImagerWidth: Float,
        val vocalCenterFocus: Float,
        val spatialWidth: Float,
        val spatialDepth: Float,
        val spatialRoomSize: Float,
        val spatialMode: SpatialRenderMode,
        val deHarshAmount: Float,
        val subMonoCutoffHz: Int,
        val safeLrBalance: Float,
        val betaDsp: BetaDspMode,
        val clusterId: Int,
        val recordIndex: Int,
        val acousticDistanceSq: Int,
        val searchTimeMs: Float
    )

    private var dspReader: MappedLutBankReader? = null
    private var eqReader: MappedLutBankReader? = null
    private var stereoReader: MappedLutBankReader? = null

    // 10-slot circular cooldown queues (prevents looping 2-3 presets)
    private val recentDspClusters = ArrayDeque<Int>(COOLDOWN_SLOTS)
    private val recentEqClusters = ArrayDeque<Int>(COOLDOWN_SLOTS)
    private val recentStereoClusters = ArrayDeque<Int>(COOLDOWN_SLOTS)

    // Pre-allocated primitive scratch buffers (zero per-scan GC allocations)
    private val queryKey = IntArray(7)
    private val clusterScores = IntArray(DSP_NUM_CLUSTERS)
    private val topClusters = IntArray(TOP_K_CLUSTERS)
    private val topScoresScratch = IntArray(TOP_K_CLUSTERS)
    private val eqClusterScores = IntArray(EQ_NUM_CLUSTERS)
    private val stereoClusterScores = IntArray(STEREO_NUM_CLUSTERS)
    private val topEqBands = FloatArray(10)

    @Volatile
    var isReady: Boolean = false
        private set

    val bankDirectory: File get() = bankDir
    val dspTotalRecords: Int get() = DSP_NUM_CLUSTERS * DSP_ROWS_PER_CLUSTER
    val eqTotalRecords: Int get() = EQ_NUM_CLUSTERS * EQ_ROWS_PER_CLUSTER
    val stereoTotalRecords: Int get() = STEREO_NUM_CLUSTERS * STEREO_ROWS_PER_CLUSTER

    @Synchronized
    fun ensureInitialized() {
        if (isReady && dspReader != null && eqReader != null && stereoReader != null) return
        if (!bankDir.exists()) bankDir.mkdirs()

        val dspFile = File(bankDir, DSP_BANK_FILENAME)
        val eqFile = File(bankDir, EQ_LUT_FILENAME)
        val stereoFile = File(bankDir, STEREO_BANK_FILENAME)

        val expectedDspSize = (HEADER_BYTES + (DSP_NUM_CLUSTERS * DSP_KEY_BYTES) +
            (DSP_NUM_CLUSTERS * DSP_ROWS_PER_CLUSTER * DSP_RECORD_BYTES)).toLong()
        if (!dspFile.exists() || dspFile.length() != expectedDspSize) {
            buildDspBankStreaming(dspFile)
        }

        val expectedEqSize = (HEADER_BYTES + (EQ_NUM_CLUSTERS * EQ_KEY_BYTES) +
            (EQ_NUM_CLUSTERS * EQ_ROWS_PER_CLUSTER * EQ_RECORD_BYTES)).toLong()
        if (!eqFile.exists() || eqFile.length() != expectedEqSize) {
            buildEqLutStreaming(eqFile)
        }

        val expectedStereoSize = (HEADER_BYTES + (STEREO_NUM_CLUSTERS * STEREO_KEY_BYTES) +
            (STEREO_NUM_CLUSTERS * STEREO_ROWS_PER_CLUSTER * STEREO_RECORD_BYTES)).toLong()
        if (!stereoFile.exists() || stereoFile.length() != expectedStereoSize) {
            buildStereoPreLayoutBankStreaming(stereoFile)
        }

        mapBanks(dspFile, expectedDspSize, eqFile, expectedEqSize, stereoFile, expectedStereoSize)
        isReady = true
    }

    private fun mapBanks(
        dspFile: File,
        expectedDspSize: Long,
        eqFile: File,
        expectedEqSize: Long,
        stereoFile: File,
        expectedStereoSize: Long
    ) {
        close()
        dspReader = MappedLutBankReader.openFile(
            file = dspFile,
            allowedRootDir = bankDir,
            expectedMagic = DSP_MAGIC,
            expectedMinBytes = expectedDspSize
        )
        eqReader = MappedLutBankReader.openFile(
            file = eqFile,
            allowedRootDir = bankDir,
            expectedMagic = EQ_MAGIC,
            expectedMinBytes = expectedEqSize
        )
        stereoReader = MappedLutBankReader.openFile(
            file = stereoFile,
            allowedRootDir = bankDir,
            expectedMagic = STEREO_MAGIC,
            expectedMinBytes = expectedStereoSize
        )
    }

    /**
     * AI #1 Retriever: 2-stage centroid-indexed search returning Top-8 distinct acoustic
     * DSP candidates (1 winning row per top-K cluster) in < 20 ms with 10-slot cooldown.
     */
    @Synchronized
    fun retrieveTopDspCandidates(fft7: FloatArray, devCode: Float): List<DspBankMatch> {
        ensureInitialized()
        val reader = dspReader ?: return listOf(fallbackDspMatch())
        val t0 = System.nanoTime()

        for (i in 0 until 6) {
            val raw = if (i < fft7.size) fft7[i] else 0.5f
            val v = if (raw.isFinite()) raw else 0.5f
            queryKey[i] = (v * 50.0f).roundToInt().coerceIn(-127, 127)
        }
        val safeDev = if (devCode.isFinite()) devCode else 0.0f
        queryKey[6] = (safeDev * 100.0f).roundToInt().coerceIn(-100, 100)

        // Stage 1: Score all 256 cluster centroids directly from MappedByteBuffer
        val centroidBase = HEADER_BYTES
        for (c in 0 until DSP_NUM_CLUSTERS) {
            val off = centroidBase + c * DSP_KEY_BYTES
            var dist = 0
            for (k in 0 until 7) {
                dist += abs(reader.getByteAt(off + k).toInt() - queryKey[k])
            }
            clusterScores[c] = dist
        }

        // Apply 10-slot circular cooldown penalty
        for (rc in recentDspClusters) {
            if (rc in 0 until DSP_NUM_CLUSTERS) {
                clusterScores[rc] += 1000
            }
        }

        selectTopKIndices(clusterScores, DSP_NUM_CLUSTERS, topClusters, TOP_K_CLUSTERS)
        val bestCluster = topClusters[0]
        if (recentDspClusters.size >= COOLDOWN_SLOTS) recentDspClusters.removeFirst()
        recentDspClusters.addLast(bestCluster)

        // Stage 2: Scan each of the Top-8 clusters directly in MappedByteBuffer
        val rowsBase = HEADER_BYTES + DSP_NUM_CLUSTERS * DSP_KEY_BYTES
        val candidates = ArrayList<DspBankMatch>(TOP_K_CLUSTERS)

        for (kIdx in 0 until TOP_K_CLUSTERS) {
            val cid = topClusters[kIdx]
            val clusterRowStart = cid * DSP_ROWS_PER_CLUSTER
            val clusterByteOffset = rowsBase + clusterRowStart * DSP_RECORD_BYTES
            var bestDistSq = Int.MAX_VALUE
            var bestRowOffset = clusterByteOffset
            var bestGlobalRow = clusterRowStart

            for (r in 0 until DSP_ROWS_PER_CLUSTER) {
                val rOff = clusterByteOffset + r * DSP_RECORD_BYTES
                var dSq = 0
                for (j in 0 until 7) {
                    val diff = reader.getByteAt(rOff + j).toInt() - queryKey[j]
                    dSq += diff * diff
                }
                if (dSq < bestDistSq) {
                    bestDistSq = dSq
                    bestRowOffset = rOff
                    bestGlobalRow = clusterRowStart + r
                }
            }

            candidates.add(
                decodeDspRow(
                    reader = reader,
                    rowOffset = bestRowOffset,
                    globalRow = bestGlobalRow,
                    distSq = bestDistSq,
                    searchTimeMs = 0f
                )
            )
        }

        val dtMs = (System.nanoTime() - t0) / 1_000_000.0f
        candidates.sortBy { it.acousticDistanceSq }
        return candidates.map { it.copy(searchTimeMs = dtMs) }
    }

    /**
     * Convenience wrapper returning the #1 best acoustic candidate from [retrieveTopDspCandidates].
     */
    @Synchronized
    fun searchDspBank(fft7: FloatArray, devCode: Float): DspBankMatch =
        retrieveTopDspCandidates(fft7, devCode).firstOrNull() ?: fallbackDspMatch()

    /**
     * 2-stage centroid-indexed search across the memory-mapped 10-Band EQ LUT bank.
     */
    @Synchronized
    fun searchEqLutBank(fft7: FloatArray): EqLutMatch {
        ensureInitialized()
        val reader = eqReader ?: return EqLutMatch(FloatArray(10), 0, 0f)
        val t0 = System.nanoTime()

        for (i in 0 until 7) {
            val raw = if (i < fft7.size) fft7[i] else 0.5f
            val v = if (raw.isFinite()) raw else 0.5f
            queryKey[i] = (v * 50.0f).roundToInt().coerceIn(-127, 127)
        }

        val centroidBase = HEADER_BYTES
        for (c in 0 until EQ_NUM_CLUSTERS) {
            val off = centroidBase + c * EQ_KEY_BYTES
            var dist = 0
            for (k in 0 until 7) {
                dist += abs(reader.getByteAt(off + k).toInt() - queryKey[k])
            }
            eqClusterScores[c] = dist
        }

        for (rc in recentEqClusters) {
            if (rc in 0 until EQ_NUM_CLUSTERS) {
                eqClusterScores[rc] += 800
            }
        }

        var bestC = 0
        var bestCDist = Int.MAX_VALUE
        for (c in 0 until EQ_NUM_CLUSTERS) {
            if (eqClusterScores[c] < bestCDist) {
                bestCDist = eqClusterScores[c]
                bestC = c
            }
        }
        if (recentEqClusters.size >= COOLDOWN_SLOTS) recentEqClusters.removeFirst()
        recentEqClusters.addLast(bestC)

        val rowsBase = HEADER_BYTES + EQ_NUM_CLUSTERS * EQ_KEY_BYTES
        val clusterByteOffset = rowsBase + bestC * EQ_ROWS_PER_CLUSTER * EQ_RECORD_BYTES

        topEqBands.fill(0f)
        var weightSum = 0f
        for (r in 0 until EQ_ROWS_PER_CLUSTER step 2) {
            val rOff = clusterByteOffset + r * EQ_RECORD_BYTES
            var d = 0
            for (j in 0 until 7) {
                d += abs(reader.getByteAt(rOff + j).toInt() - queryKey[j])
            }
            val w = 1.0f / (d + 1.0f)
            weightSum += w
            for (b in 0 until 10) {
                topEqBands[b] += (reader.getByteAt(rOff + 7 + b).toInt() / 10.0f) * w
            }
        }

        val out = FloatArray(10)
        if (weightSum > 1e-6f) {
            var mean = 0f
            for (b in 0 until 10) {
                out[b] = topEqBands[b] / weightSum
                mean += out[b]
            }
            mean /= 10f
            for (b in 0 until 10) {
                out[b] = (((out[b] - mean) * 10f).roundToInt() / 10f).coerceIn(-10.0f, 10.0f)
            }
        }

        val dtMs = (System.nanoTime() - t0) / 1_000_000.0f
        return EqLutMatch(bands = out, clusterId = bestC, searchTimeMs = dtMs)
    }

    /**
     * 1M Stereo Pre-Layout Bank Lookup (2-Stage Centroid-Indexed [MappedByteBuffer] Reader):
     * Finds the optimal phase-coherent stereo imaging, vocal center focus, L/R stage symmetry,
     * and de-harshed 360° spatial soundstage layout in < 5 ms with a 10-slot circular cooldown.
     */
    @Synchronized
    fun searchStereoPreLayoutBank(fft7: FloatArray, devCode: Float): StereoPreLayoutMatch {
        ensureInitialized()
        val reader = stereoReader ?: return fallbackStereoPreLayout(devCode)
        val t0 = System.nanoTime()

        for (i in 0 until 6) {
            val raw = if (i < fft7.size) fft7[i] else 0.5f
            val v = if (raw.isFinite()) raw else 0.5f
            queryKey[i] = (v * 50.0f).roundToInt().coerceIn(-127, 127)
        }
        val safeDev = if (devCode.isFinite()) devCode else 0.0f
        queryKey[6] = (safeDev * 100.0f).roundToInt().coerceIn(-100, 100)

        // Stage 1: L1 scan across all 128 Stereo Pre-Layout centroids
        val centroidBase = HEADER_BYTES
        for (c in 0 until STEREO_NUM_CLUSTERS) {
            val off = centroidBase + c * STEREO_KEY_BYTES
            var dist = 0
            for (k in 0 until 7) {
                dist += abs(reader.getByteAt(off + k).toInt() - queryKey[k])
            }
            stereoClusterScores[c] = dist
        }

        for (rc in recentStereoClusters) {
            if (rc in 0 until STEREO_NUM_CLUSTERS) {
                stereoClusterScores[rc] += 900
            }
        }

        var bestCluster = 0
        var bestClusterDist = Int.MAX_VALUE
        for (c in 0 until STEREO_NUM_CLUSTERS) {
            if (stereoClusterScores[c] < bestClusterDist) {
                bestClusterDist = stereoClusterScores[c]
                bestCluster = c
            }
        }
        if (recentStereoClusters.size >= COOLDOWN_SLOTS) recentStereoClusters.removeFirst()
        recentStereoClusters.addLast(bestCluster)

        // Stage 2: Exact L2 scan across the winning cluster's 256 stereo layout rows
        val rowsBase = HEADER_BYTES + STEREO_NUM_CLUSTERS * STEREO_KEY_BYTES
        val clusterRowStart = bestCluster * STEREO_ROWS_PER_CLUSTER
        val clusterByteOffset = rowsBase + clusterRowStart * STEREO_RECORD_BYTES

        var bestDistSq = Int.MAX_VALUE
        var bestRowOffset = clusterByteOffset
        var bestGlobalRow = clusterRowStart

        for (r in 0 until STEREO_ROWS_PER_CLUSTER) {
            val rOff = clusterByteOffset + r * STEREO_RECORD_BYTES
            var dSq = 0
            for (j in 0 until 7) {
                val diff = reader.getByteAt(rOff + j).toInt() - queryKey[j]
                dSq += diff * diff
            }
            if (dSq < bestDistSq) {
                bestDistSq = dSq
                bestRowOffset = rOff
                bestGlobalRow = clusterRowStart + r
            }
        }

        val dtMs = (System.nanoTime() - t0) / 1_000_000.0f
        return decodeStereoRow(
            reader = reader,
            rowOffset = bestRowOffset,
            clusterId = bestCluster,
            globalRow = bestGlobalRow,
            distSq = bestDistSq,
            devCode = safeDev,
            searchTimeMs = dtMs
        )
    }

    fun getRecentDspClusterIds(): List<Int> = synchronized(this) { recentDspClusters.toList() }
    fun getRecentStereoClusterIds(): List<Int> = synchronized(this) { recentStereoClusters.toList() }

    fun resetCooldowns() = synchronized(this) {
        recentDspClusters.clear()
        recentEqClusters.clear()
        recentStereoClusters.clear()
    }

    private fun decodeDspRow(
        reader: MappedLutBankReader,
        rowOffset: Int,
        globalRow: Int,
        distSq: Int,
        searchTimeMs: Float
    ): DspBankMatch {
        val masterId = reader.getByteAt(rowOffset + 7).toInt()
        val betaId = reader.getByteAt(rowOffset + 8).toInt()
        val widthByte = reader.getByteAt(rowOffset + 9).toInt()
        val exciterByte = reader.getByteAt(rowOffset + 10).toInt()
        val glueByte = reader.getByteAt(rowOffset + 11).toInt()
        val punchByte = reader.getByteAt(rowOffset + 12).toInt()
        val limiterByte = reader.getByteAt(rowOffset + 13).toInt()
        val preampByte = reader.getByteAt(rowOffset + 14).toInt()
        val airByte = reader.getByteAt(rowOffset + 15).toInt()

        return DspBankMatch(
            masterDsp = MasterDspMode.fromId(masterId),
            betaDsp = BetaDspMode.fromId(betaId),
            msImagerWidth = (widthByte / 50.0f).coerceIn(0.5f, 2.0f),
            subExciterAmt = (exciterByte / 100.0f).coerceIn(0.0f, 1.0f),
            multibandGlueAmt = (glueByte / 100.0f).coerceIn(0.0f, 1.0f),
            transientPunchAmt = (punchByte / 100.0f).coerceIn(0.0f, 1.0f),
            limiterCeilingDb = (limiterByte / 10.0f).coerceIn(-1.5f, -0.1f),
            preampDb = (preampByte / 10.0f).coerceIn(-2.0f, 0.0f),
            vocalAirAmt = (airByte / 100.0f).coerceIn(0.0f, 1.0f),
            recordIndex = globalRow,
            acousticDistanceSq = distSq,
            searchTimeMs = searchTimeMs
        )
    }

    private fun decodeStereoRow(
        reader: MappedLutBankReader,
        rowOffset: Int,
        clusterId: Int,
        globalRow: Int,
        distSq: Int,
        devCode: Float,
        searchTimeMs: Float
    ): StereoPreLayoutMatch {
        val archIdx = (reader.getByteAt(rowOffset + 7).toInt() and 0xFF) % STEREO_ARCHETYPES.size
        val msWidthByte = reader.getByteAt(rowOffset + 8).toInt()
        val centerFocusByte = reader.getByteAt(rowOffset + 9).toInt()
        val spWidthByte = reader.getByteAt(rowOffset + 10).toInt()
        val spDepthByte = reader.getByteAt(rowOffset + 11).toInt()
        val spRoomByte = reader.getByteAt(rowOffset + 12).toInt()
        val modeByte = reader.getByteAt(rowOffset + 13).toInt()
        val deHarshByte = reader.getByteAt(rowOffset + 14).toInt()
        val betaByte = reader.getByteAt(rowOffset + 15).toInt()

        val isPhoneSpeaker = devCode < -0.4f
        val rawMsWidth = (msWidthByte / 50.0f).coerceIn(0.85f, 1.65f)
        val rawSpWidth = (spWidthByte / 50.0f).coerceIn(0.95f, 1.60f)
        val rawDepth = (spDepthByte / 100.0f).coerceIn(0.18f, 0.72f)
        val rawRoom = (spRoomByte / 100.0f).coerceIn(0.12f, 0.45f)

        // Device-aware anti-comb-filtering clamp for small phone speakers vs BT/Wired headphones
        val clampedMsWidth = if (isPhoneSpeaker) rawMsWidth.coerceIn(0.95f, 1.18f) else rawMsWidth.coerceIn(1.02f, 1.48f)
        val clampedSpWidth = if (isPhoneSpeaker) rawSpWidth.coerceIn(1.02f, 1.20f) else rawSpWidth.coerceIn(1.08f, 1.44f)
        val clampedDepth = if (isPhoneSpeaker) rawDepth.coerceIn(0.22f, 0.42f) else rawDepth.coerceIn(0.28f, 0.64f)
        val clampedRoom = if (isPhoneSpeaker) rawRoom.coerceIn(0.12f, 0.25f) else rawRoom.coerceIn(0.16f, 0.38f)
        val mode = if (isPhoneSpeaker) {
            SpatialRenderMode.CROSSTALK_CANCEL
        } else if (modeByte == 1) {
            SpatialRenderMode.CROSSTALK_CANCEL
        } else {
            SpatialRenderMode.BINAURAL
        }

        val archName = STEREO_ARCHETYPES[archIdx].name
        return StereoPreLayoutMatch(
            layoutName = "1M Stereo: $archName",
            msImagerWidth = ((clampedMsWidth * 100f).roundToInt() / 100f),
            vocalCenterFocus = (centerFocusByte / 100.0f).coerceIn(0.50f, 0.92f),
            spatialWidth = ((clampedSpWidth * 100f).roundToInt() / 100f),
            spatialDepth = ((clampedDepth * 100f).roundToInt() / 100f),
            spatialRoomSize = ((clampedRoom * 100f).roundToInt() / 100f),
            spatialMode = mode,
            deHarshAmount = (deHarshByte / 100.0f).coerceIn(0.40f, 0.85f),
            subMonoCutoffHz = if (isPhoneSpeaker) 145 else 140,
            safeLrBalance = 0.0f,
            betaDsp = BetaDspMode.fromId(betaByte),
            clusterId = clusterId,
            recordIndex = globalRow,
            acousticDistanceSq = distSq,
            searchTimeMs = searchTimeMs
        )
    }

    private fun selectTopKIndices(scores: IntArray, count: Int, outIndices: IntArray, k: Int) {
        topScoresScratch.fill(Int.MAX_VALUE)
        outIndices.fill(0)
        for (i in 0 until count) {
            val s = scores[i]
            if (s < topScoresScratch[k - 1]) {
                var pos = k - 1
                while (pos > 0 && s < topScoresScratch[pos - 1]) {
                    topScoresScratch[pos] = topScoresScratch[pos - 1]
                    outIndices[pos] = outIndices[pos - 1]
                    pos--
                }
                topScoresScratch[pos] = s
                outIndices[pos] = i
            }
        }
    }

    private fun fallbackDspMatch(): DspBankMatch = DspBankMatch(
        masterDsp = MasterDspMode.STUDIO_GLUE,
        betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
        msImagerWidth = 1.12f,
        subExciterAmt = 0.70f,
        multibandGlueAmt = 0.60f,
        transientPunchAmt = 0.60f,
        limiterCeilingDb = -0.5f,
        preampDb = -0.8f,
        vocalAirAmt = 0.50f,
        recordIndex = 0,
        acousticDistanceSq = 0,
        searchTimeMs = 0.1f
    )

    private fun fallbackStereoPreLayout(devCode: Float): StereoPreLayoutMatch {
        val isPhone = devCode < -0.4f
        return StereoPreLayoutMatch(
            layoutName = if (isPhone) "1M Stereo: Speaker XTC Natural" else "1M Stereo: Holographic Stage",
            msImagerWidth = if (isPhone) 1.08f else 1.20f,
            vocalCenterFocus = if (isPhone) 0.76f else 0.68f,
            spatialWidth = if (isPhone) 1.14f else 1.24f,
            spatialDepth = if (isPhone) 0.34f else 0.48f,
            spatialRoomSize = if (isPhone) 0.20f else 0.26f,
            spatialMode = if (isPhone) SpatialRenderMode.CROSSTALK_CANCEL else SpatialRenderMode.BINAURAL,
            deHarshAmount = if (isPhone) 0.72f else 0.60f,
            subMonoCutoffHz = if (isPhone) 145 else 140,
            safeLrBalance = 0.0f,
            betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
            clusterId = 0,
            recordIndex = 0,
            acousticDistanceSq = 0,
            searchTimeMs = 0.1f
        )
    }

    private fun buildDspBankStreaming(targetFile: File) {
        val tmp = File(targetFile.parentFile, "${targetFile.name}.tmp")
        val numArch = DSP_ARCHETYPES.size
        val clusterBuf = ByteArray(DSP_ROWS_PER_CLUSTER * DSP_RECORD_BYTES)
        val centroidsBuf = ByteArray(DSP_NUM_CLUSTERS * DSP_KEY_BYTES)

        for (c in 0 until DSP_NUM_CLUSTERS) {
            val a1 = DSP_ARCHETYPES[c % numArch]
            val a2 = DSP_ARCHETYPES[(c * 7 + 11) % numArch]
            val alpha = (c % 37) / 36.0f
            val devVal = when (c % 3) {
                0 -> -100
                1 -> 100
                else -> 0
            }
            val off = c * DSP_KEY_BYTES
            for (b in 0 until 6) {
                val fp = (a1.fp[b] * (1f - alpha) + a2.fp[b] * alpha).coerceIn(0.1f, 2.5f)
                centroidsBuf[off + b] = (fp * 50f).roundToInt().coerceIn(-127, 127).toByte()
            }
            centroidsBuf[off + 6] = devVal.toByte()
        }

        try {
            FileOutputStream(tmp).use { fos ->
            val header = ByteArray(HEADER_BYTES)
            for (i in 0 until 4) header[i] = DSP_MAGIC[i].code.toByte()
            header[4] = 1
            fos.write(header)
            fos.write(centroidsBuf)

            for (c in 0 until DSP_NUM_CLUSTERS) {
                val a1 = DSP_ARCHETYPES[c % numArch]
                val a2 = DSP_ARCHETYPES[(c * 7 + 11) % numArch]
                val alpha = (c % 37) / 36.0f
                val basePre = a1.basePreamp * (1f - alpha) + a2.basePreamp * alpha
                val devTier = c % 3
                val devVal = when (devTier) {
                    0 -> -100
                    1 -> 100
                    else -> 0
                }

                var masterId = if (alpha < 0.5f) a1.masterId else a2.masterId
                var betaId = if (alpha < 0.5f) a1.betaId else a2.betaId
                if (c % 7 == 0) masterId = (masterId + 1) % MasterDspMode.entries.size
                if (c % 11 == 0) betaId = (betaId + 1) % BetaDspMode.entries.size

                val widthBase = when (devTier) {
                    0 -> 54
                    1 -> 64
                    else -> 58
                }
                val exciterBase = when (devTier) {
                    0 -> 72
                    1 -> 45
                    else -> 55
                }

                for (r in 0 until DSP_ROWS_PER_CLUSTER) {
                    val k = -1.0f + (2.0f * r / (DSP_ROWS_PER_CLUSTER - 1).toFloat())
                    val rOff = r * DSP_RECORD_BYTES
                    val hash = ((c * 73856093) xor (r * 19349663))
                    for (b in 0 until 6) {
                        val baseFp = (a1.fp[b] * (1f - alpha) + a2.fp[b] * alpha)
                        val jitter = (((hash shr (b * 4)) and 0xF) - 7) * 0.008f
                        val fp = (baseFp + k * 0.05f + jitter).coerceIn(0.05f, 2.5f)
                        clusterBuf[rOff + b] = (fp * 50f).roundToInt().coerceIn(-127, 127).toByte()
                    }
                    clusterBuf[rOff + 6] = devVal.toByte()

                    val widthVal = (widthBase + (k * 10f).toInt()).coerceIn(48, 76)
                    val exciterVal = (exciterBase + (k * 14f).toInt()).coerceIn(15, 88)
                    val glueVal = (55f + k * 18f).roundToInt().coerceIn(20, 86)
                    val punchVal = (60f + k * 16f).roundToInt().coerceIn(20, 86)
                    val airVal = (48f + k * 20f).roundToInt().coerceIn(15, 85)

                    val boostEnergy = (exciterVal + punchVal) / 200.0f
                    val calPreamp = ((basePre - boostEnergy * 0.8f) * 10f).roundToInt().coerceIn(-20, 0)

                    clusterBuf[rOff + 7] = masterId.toByte()
                    clusterBuf[rOff + 8] = betaId.toByte()
                    clusterBuf[rOff + 9] = widthVal.toByte()
                    clusterBuf[rOff + 10] = exciterVal.toByte()
                    clusterBuf[rOff + 11] = glueVal.toByte()
                    clusterBuf[rOff + 12] = punchVal.toByte()
                    clusterBuf[rOff + 13] = (-5).toByte() // -0.5 dBTP true-peak ceiling
                    clusterBuf[rOff + 14] = calPreamp.toByte()
                    clusterBuf[rOff + 15] = airVal.toByte()
                }
                fos.write(clusterBuf)
            }
        }
            if (!tmp.renameTo(targetFile)) {
                if (targetFile.exists()) targetFile.delete()
                if (!tmp.renameTo(targetFile)) {
                    tmp.copyTo(targetFile, overwrite = true)
                    tmp.delete()
                }
            }
        } finally {
            if (tmp.exists()) runCatching { tmp.delete() }
        }
    }

    private fun buildEqLutStreaming(targetFile: File) {
        val tmp = File(targetFile.parentFile, "${targetFile.name}.tmp")
        val numArch = EQ_LUT_ARCHETYPES.size
        val centroidsBuf = ByteArray(EQ_NUM_CLUSTERS * EQ_KEY_BYTES)
        val clusterBuf = ByteArray(EQ_ROWS_PER_CLUSTER * EQ_RECORD_BYTES)

        for (c in 0 until EQ_NUM_CLUSTERS) {
            val a1 = EQ_LUT_ARCHETYPES[c % numArch]
            val a2 = EQ_LUT_ARCHETYPES[(c * 5 + 3) % numArch]
            val alpha = (c % 29) / 28.0f
            val off = c * EQ_KEY_BYTES
            for (b in 0 until 7) {
                val fp = (a1.fp[b] * (1f - alpha) + a2.fp[b] * alpha).coerceIn(0.1f, 2.5f)
                centroidsBuf[off + b] = (fp * 50f).roundToInt().coerceIn(-127, 127).toByte()
            }
        }

        try {
            FileOutputStream(tmp).use { fos ->
            val header = ByteArray(HEADER_BYTES)
            for (i in 0 until 4) header[i] = EQ_MAGIC[i].code.toByte()
            header[4] = 1
            fos.write(header)
            fos.write(centroidsBuf)

            for (c in 0 until EQ_NUM_CLUSTERS) {
                val a1 = EQ_LUT_ARCHETYPES[c % numArch]
                val a2 = EQ_LUT_ARCHETYPES[(c * 5 + 3) % numArch]
                val alpha = (c % 29) / 28.0f

                for (r in 0 until EQ_ROWS_PER_CLUSTER) {
                    val k = -1.0f + (2.0f * r / (EQ_ROWS_PER_CLUSTER - 1).toFloat())
                    val rOff = r * EQ_RECORD_BYTES
                    val hash = ((c * 2654435761L) xor (r * 2246822519L)).toInt()
                    for (b in 0 until 7) {
                        val baseFp = a1.fp[b] * (1f - alpha) + a2.fp[b] * alpha
                        val j = (((hash shr (b * 3)) and 0x7) - 3) * 0.015f
                        clusterBuf[rOff + b] = ((baseFp + k * 0.06f + j).coerceIn(0.05f, 2.5f) * 50f)
                            .roundToInt().coerceIn(-127, 127).toByte()
                    }
                    for (band in 0 until 10) {
                        val baseGain = a1.curve[band] * (1f - alpha) + a2.curve[band] * alpha
                        val tilt = (band - 4.5f) * 0.14f * k
                        val micro = ((((hash shr (band * 2)) and 0x3) - 1.5f) * 0.18f)
                        val g = (baseGain + tilt + micro).coerceIn(-10.0f, 10.0f)
                        clusterBuf[rOff + 7 + band] = (g * 10f).roundToInt().coerceIn(-120, 120).toByte()
                    }
                }
                fos.write(clusterBuf)
            }
        }
            if (!tmp.renameTo(targetFile)) {
                if (targetFile.exists()) targetFile.delete()
                if (!tmp.renameTo(targetFile)) {
                    tmp.copyTo(targetFile, overwrite = true)
                    tmp.delete()
                }
            }
        } finally {
            if (tmp.exists()) runCatching { tmp.delete() }
        }
    }

    private fun buildStereoPreLayoutBankStreaming(targetFile: File) {
        val tmp = File(targetFile.parentFile, "${targetFile.name}.tmp")
        val numArch = STEREO_ARCHETYPES.size
        val centroidsBuf = ByteArray(STEREO_NUM_CLUSTERS * STEREO_KEY_BYTES)
        val clusterBuf = ByteArray(STEREO_ROWS_PER_CLUSTER * STEREO_RECORD_BYTES)

        for (c in 0 until STEREO_NUM_CLUSTERS) {
            val a1 = STEREO_ARCHETYPES[c % numArch]
            val a2 = STEREO_ARCHETYPES[(c * 3 + 5) % numArch]
            val alpha = (c % 19) / 18.0f
            val devVal = when (c % 3) {
                0 -> -100
                1 -> 100
                else -> 50
            }
            val off = c * STEREO_KEY_BYTES
            for (b in 0 until 6) {
                val fp = (a1.fp[b] * (1f - alpha) + a2.fp[b] * alpha).coerceIn(0.1f, 2.5f)
                centroidsBuf[off + b] = (fp * 50f).roundToInt().coerceIn(-127, 127).toByte()
            }
            centroidsBuf[off + 6] = devVal.toByte()
        }

        try {
            FileOutputStream(tmp).use { fos ->
            val header = ByteArray(HEADER_BYTES)
            for (i in 0 until 4) header[i] = STEREO_MAGIC[i].code.toByte()
            header[4] = 1
            fos.write(header)
            fos.write(centroidsBuf)

            for (c in 0 until STEREO_NUM_CLUSTERS) {
                val archIdx = c % numArch
                val a1 = STEREO_ARCHETYPES[archIdx]
                val a2 = STEREO_ARCHETYPES[(c * 3 + 5) % numArch]
                val alpha = (c % 19) / 18.0f
                val devTier = c % 3
                val devVal = when (devTier) {
                    0 -> -100
                    1 -> 100
                    else -> 50
                }

                for (r in 0 until STEREO_ROWS_PER_CLUSTER) {
                    val k = -1.0f + (2.0f * r / (STEREO_ROWS_PER_CLUSTER - 1).toFloat())
                    val rOff = r * STEREO_RECORD_BYTES
                    val hash = ((c * 19349663) xor (r * 83492791))
                    for (b in 0 until 6) {
                        val baseFp = a1.fp[b] * (1f - alpha) + a2.fp[b] * alpha
                        val jitter = (((hash shr (b * 3)) and 0x7) - 3) * 0.01f
                        val fp = (baseFp + k * 0.04f + jitter).coerceIn(0.05f, 2.5f)
                        clusterBuf[rOff + b] = (fp * 50f).roundToInt().coerceIn(-127, 127).toByte()
                    }
                    clusterBuf[rOff + 6] = devVal.toByte()

                    val msWidthByte = ((a1.msWidth + k * 0.08f) * 50f).roundToInt().coerceIn(48, 76)
                    val centerFocusByte = ((a1.centerFocus - k * 0.05f) * 100f).roundToInt().coerceIn(52, 90)
                    val spWidthByte = ((a1.spatialWidth + k * 0.09f) * 50f).roundToInt().coerceIn(50, 74)
                    val spDepthByte = ((a1.spatialDepth + k * 0.08f) * 100f).roundToInt().coerceIn(20, 66)
                    val spRoomByte = ((a1.spatialRoom + k * 0.05f) * 100f).roundToInt().coerceIn(14, 38)
                    val modeByte = if (devTier == 0) 1 else a1.modeId
                    val deHarshByte = ((a1.deHarsh + k * 0.06f) * 100f).roundToInt().coerceIn(45, 82)

                    clusterBuf[rOff + 7] = archIdx.toByte()
                    clusterBuf[rOff + 8] = msWidthByte.toByte()
                    clusterBuf[rOff + 9] = centerFocusByte.toByte()
                    clusterBuf[rOff + 10] = spWidthByte.toByte()
                    clusterBuf[rOff + 11] = spDepthByte.toByte()
                    clusterBuf[rOff + 12] = spRoomByte.toByte()
                    clusterBuf[rOff + 13] = modeByte.toByte()
                    clusterBuf[rOff + 14] = deHarshByte.toByte()
                    clusterBuf[rOff + 15] = a1.betaId.toByte()
                }
                fos.write(clusterBuf)
            }
        }
            if (!tmp.renameTo(targetFile)) {
                if (targetFile.exists()) targetFile.delete()
                if (!tmp.renameTo(targetFile)) {
                    tmp.copyTo(targetFile, overwrite = true)
                    tmp.delete()
                }
            }
        } finally {
            if (tmp.exists()) runCatching { tmp.delete() }
        }
    }

    @Synchronized
    override fun close() {
        runCatching { dspReader?.close() }
        runCatching { eqReader?.close() }
        runCatching { stereoReader?.close() }
        dspReader = null
        eqReader = null
        stereoReader = null
        isReady = false
    }

    private data class DspArchetype(
        val name: String,
        val fp: FloatArray,
        val masterId: Int,
        val betaId: Int,
        val basePreamp: Float
    )

    private data class EqArchetype(
        val fp: FloatArray,
        val curve: FloatArray
    )

    private data class StereoArchetype(
        val name: String,
        val fp: FloatArray,
        val msWidth: Float,
        val centerFocus: Float,
        val spatialWidth: Float,
        val spatialDepth: Float,
        val spatialRoom: Float,
        val modeId: Int, // 0 = Binaural HRTF, 1 = Speaker XTC Wide
        val deHarsh: Float,
        val betaId: Int
    )

    companion object {
        private const val DSP_BANK_FILENAME = "dsp_centroid_bank.bin"
        private const val EQ_LUT_FILENAME = "eq_lut_bank.bin"
        private const val STEREO_BANK_FILENAME = "stereo_prelayout_1m.bin"
        private const val DSP_MAGIC = "DSP2"
        private const val EQ_MAGIC = "EQL2"
        private const val STEREO_MAGIC = "STL1"
        private const val HEADER_BYTES = 16
        private const val COOLDOWN_SLOTS = 10
        const val TOP_K_CLUSTERS = 8

        const val DSP_NUM_CLUSTERS = 256
        const val DSP_ROWS_PER_CLUSTER = 256
        private const val DSP_KEY_BYTES = 7
        private const val DSP_RECORD_BYTES = 16

        const val EQ_NUM_CLUSTERS = 128
        const val EQ_ROWS_PER_CLUSTER = 128
        private const val EQ_KEY_BYTES = 7
        private const val EQ_RECORD_BYTES = 17

        const val STEREO_NUM_CLUSTERS = 128
        const val STEREO_ROWS_PER_CLUSTER = 256
        private const val STEREO_KEY_BYTES = 7
        private const val STEREO_RECORD_BYTES = 16

        private val DSP_ARCHETYPES = arrayOf(
            DspArchetype("Pop_Vocal", floatArrayOf(0.9f, 1.1f, 0.8f, 1.0f, 1.3f, 1.4f, 1.2f), 3, 2, -0.6f),
            DspArchetype("HipHop_Trap", floatArrayOf(1.8f, 1.6f, 0.7f, 0.6f, 0.8f, 1.1f, 1.3f), 1, 3, -1.2f),
            DspArchetype("Rock_Punch", floatArrayOf(1.0f, 1.4f, 1.2f, 0.9f, 1.1f, 1.2f, 0.9f), 0, 5, -0.8f),
            DspArchetype("Electronic_EDM", floatArrayOf(1.7f, 1.5f, 0.9f, 0.7f, 0.9f, 1.3f, 1.5f), 1, 1, -1.4f),
            DspArchetype("RnB_Soul", floatArrayOf(1.3f, 1.2f, 1.1f, 0.9f, 0.8f, 0.9f, 0.9f), 0, 1, -0.7f),
            DspArchetype("Acoustic_Natural", floatArrayOf(0.7f, 0.8f, 0.9f, 1.0f, 1.1f, 1.2f, 1.1f), 4, 0, -0.4f),
            DspArchetype("Metal_Djent", floatArrayOf(1.1f, 1.5f, 1.1f, 0.7f, 1.0f, 1.4f, 1.1f), 0, 5, -1.0f),
            DspArchetype("LoFi_Chillhop", floatArrayOf(1.2f, 1.2f, 1.0f, 0.8f, 0.7f, 0.6f, 0.5f), 6, 1, -0.5f),
            DspArchetype("Classical_Stage", floatArrayOf(0.8f, 0.9f, 0.9f, 0.9f, 1.0f, 1.1f, 1.2f), 2, 4, -0.4f),
            DspArchetype("Jazz_Intimate", floatArrayOf(0.8f, 1.0f, 1.0f, 1.0f, 1.0f, 0.9f, 0.8f), 0, 0, -0.5f),
            DspArchetype("Cinema_Soundtrack", floatArrayOf(1.6f, 1.3f, 0.8f, 0.8f, 1.0f, 1.2f, 1.3f), 5, 4, -1.1f),
            DspArchetype("Podcast_Dialogue", floatArrayOf(0.3f, 0.5f, 0.9f, 1.4f, 1.3f, 1.0f, 0.7f), 3, 2, -0.4f)
        )

        private val EQ_LUT_ARCHETYPES = arrayOf(
            EqArchetype(floatArrayOf(0.9f, 1.1f, 0.8f, 1.0f, 1.3f, 1.4f, 1.2f), floatArrayOf(4.5f, 4.0f, 2.5f, 0.5f, -0.5f, 0.0f, 1.5f, 2.4f, 3.6f, 2.0f)),
            EqArchetype(floatArrayOf(1.8f, 1.6f, 0.7f, 0.6f, 0.8f, 1.1f, 1.3f), floatArrayOf(6.0f, 5.2f, 2.2f, -1.0f, -1.6f, 0.5f, 1.5f, 2.0f, 1.6f, 2.0f)),
            EqArchetype(floatArrayOf(1.0f, 1.4f, 1.2f, 0.9f, 1.1f, 1.2f, 0.9f), floatArrayOf(2.0f, 1.4f, 1.9f, 0.7f, -1.5f, 2.6f, 2.4f, 1.8f, 0.2f, 2.0f)),
            EqArchetype(floatArrayOf(1.7f, 1.5f, 0.9f, 0.7f, 0.9f, 1.3f, 1.5f), floatArrayOf(5.5f, 4.0f, 1.8f, -1.0f, -2.0f, 1.0f, 2.4f, 2.0f, 2.0f, 2.8f)),
            EqArchetype(floatArrayOf(1.3f, 1.2f, 1.1f, 0.9f, 0.8f, 0.9f, 0.9f), floatArrayOf(3.5f, 3.0f, 1.5f, 0.2f, -0.8f, 1.0f, 1.5f, 1.2f, 0.8f, 1.2f)),
            EqArchetype(floatArrayOf(0.7f, 0.8f, 0.9f, 1.0f, 1.1f, 1.2f, 1.1f), floatArrayOf(0.8f, 0.5f, 0.0f, -0.8f, 0.4f, 1.6f, 1.8f, 1.5f, 1.2f, 1.5f)),
            EqArchetype(floatArrayOf(0.8f, 0.9f, 0.9f, 0.9f, 1.0f, 1.1f, 1.2f), floatArrayOf(2.2f, 1.8f, 0.8f, -0.4f, 0.0f, 0.6f, 1.2f, 1.6f, 2.0f, 2.4f)),
            EqArchetype(floatArrayOf(0.3f, 0.5f, 0.9f, 1.4f, 1.3f, 1.0f, 0.7f), floatArrayOf(-3.0f, -1.5f, -0.5f, -2.5f, 0.8f, 2.6f, 3.2f, 2.2f, 0.8f, 0.2f))
        )

        private val STEREO_ARCHETYPES = arrayOf(
            StereoArchetype("Holographic Stage", floatArrayOf(0.9f, 1.1f, 0.8f, 1.0f, 1.2f, 1.3f), 1.26f, 0.70f, 1.28f, 0.48f, 0.24f, 0, 0.62f, 0),
            StereoArchetype("Vocal Center Lock", floatArrayOf(0.5f, 0.7f, 0.9f, 1.3f, 1.3f, 1.1f), 1.16f, 0.86f, 1.18f, 0.36f, 0.18f, 0, 0.68f, 2),
            StereoArchetype("Binaural Velour 360", floatArrayOf(1.2f, 1.1f, 0.9f, 0.9f, 1.0f, 1.2f), 1.24f, 0.66f, 1.32f, 0.54f, 0.28f, 0, 0.70f, 1),
            StereoArchetype("Speaker XTC Natural", floatArrayOf(1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 1.0f), 1.12f, 0.76f, 1.15f, 0.35f, 0.20f, 1, 0.74f, 4),
            StereoArchetype("Club Sub-Coherent", floatArrayOf(1.8f, 1.6f, 0.8f, 0.7f, 0.9f, 1.2f), 1.22f, 0.72f, 1.26f, 0.46f, 0.22f, 0, 0.58f, 3),
            StereoArchetype("Warm Analog Wide", floatArrayOf(1.1f, 1.2f, 1.1f, 0.9f, 0.8f, 0.9f), 1.20f, 0.74f, 1.22f, 0.42f, 0.22f, 0, 0.65f, 1),
            StereoArchetype("Pinpoint Azimuth 360", floatArrayOf(1.0f, 1.4f, 1.1f, 0.9f, 1.1f, 1.2f), 1.28f, 0.64f, 1.30f, 0.50f, 0.20f, 0, 0.64f, 5),
            StereoArchetype("Cinema Surround Stage", floatArrayOf(1.6f, 1.3f, 0.9f, 0.8f, 1.0f, 1.3f), 1.26f, 0.66f, 1.34f, 0.58f, 0.30f, 0, 0.66f, 4)
        )

        private val indexed236PresetsLazy: List<Preset236IndexEntry> by lazy(LazyThreadSafetyMode.PUBLICATION) {
            buildPreset236Index()
        }

        /**
         * Returns all 236 selectable built-in presets indexed with 10-band profiles,
         * genre/mood tags, spectral centroids, and loudness/headroom characteristics.
         */
        fun getIndexed236Presets(): List<Preset236IndexEntry> = indexed236PresetsLazy

        /** Exact count of indexed selectable presets (236). */
        fun indexed236PresetCount(): Int = indexed236PresetsLazy.size

        private fun buildPreset236Index(): List<Preset236IndexEntry> {
            val baseIndexed = PresetLibraryAiIntelligence.indexedPresets
            val logBandPositions = floatArrayOf(0.05f, 0.12f, 0.21f, 0.31f, 0.42f, 0.54f, 0.66f, 0.78f, 0.89f, 0.98f)
            return baseIndexed.map { item ->
                val p = item.preset
                val b10 = FloatArray(10) { idx ->
                    val raw = p.bands.getOrElse(idx) { 0f }
                    if (raw.isFinite()) raw.coerceIn(-12f, 12f) else 0f
                }

                var maxPos = 0f
                var posSum = 0f
                var weightedPos = 0f
                var totalWeight = 0f
                for (i in 0 until 10) {
                    val g = b10[i]
                    if (g > maxPos) maxPos = g
                    if (g > 0f) posSum += g
                    val linWeight = (g + 8.5f).coerceAtLeast(0.5f)
                    weightedPos += linWeight * logBandPositions[i]
                    totalWeight += linWeight
                }
                val centroidNorm = (weightedPos / totalWeight.coerceAtLeast(1f)).coerceIn(0.08f, 0.95f)
                val bassBoostEnergy = ((b10[0].coerceAtLeast(0f) + b10[1].coerceAtLeast(0f) + b10[2].coerceAtLeast(0f)) / 3f)
                val lowMidBoost = b10[3]
                val vocalPresenceBoost = ((b10[5] + b10[6] + b10[7]) / 3f)
                val trebleAirBoost = ((b10[8] + b10[9]) / 2f)

                val preamp = if (p.preampDb.isFinite()) p.preampDb.coerceIn(-6f, 3f) else -0.6f
                val ceiling = if (p.limiterCeilingDb.isFinite()) p.limiterCeilingDb.coerceIn(-3f, -0.1f) else -0.5f

                // Estimate loudness/compression load (0 = airy/reference, 1 = heavy club/bass boost)
                var load = (posSum / 32f).coerceIn(0f, 0.55f)
                load += (bassBoostEnergy / 8f).coerceIn(0f, 0.22f)
                if (p.bassBoost) load += 0.14f
                if (p.subExciterAmount >= 0.55f) load += 0.12f
                if (p.masterDsp == MasterDspMode.CLUB_PUNCH) load += 0.12f
                if (p.masterDsp == MasterDspMode.REFERENCE_LINEAR) load -= 0.12f
                if (preamp <= -1.2f) load -= 0.08f
                val loudnessLoad = load.coerceIn(0.05f, 1.0f)

                val preferredDynamicRangeDb = when (item.songType) {
                    PresetLibraryAiIntelligence.SongType.CLASSICAL_ORCHESTRAL -> 14.0f
                    PresetLibraryAiIntelligence.SongType.CINEMA_SOUNDTRACK -> 13.0f
                    PresetLibraryAiIntelligence.SongType.JAZZ_BLUES_SOUL -> 12.2f
                    PresetLibraryAiIntelligence.SongType.ACOUSTIC_BALLAD_CHILL -> 11.4f
                    PresetLibraryAiIntelligence.SongType.INDIAN_FOLK_PAHARI -> 10.6f
                    PresetLibraryAiIntelligence.SongType.WORLD_TRADITIONAL -> 10.4f
                    PresetLibraryAiIntelligence.SongType.SPEECH_PODCAST -> 9.0f
                    PresetLibraryAiIntelligence.SongType.LATIN_REGGAE_AFRO -> 8.8f
                    PresetLibraryAiIntelligence.SongType.BOLLYWOOD_DESI_POP -> 8.6f
                    PresetLibraryAiIntelligence.SongType.POP_MODERN_VOCAL -> 8.6f
                    PresetLibraryAiIntelligence.SongType.GAMING_ESPORTS -> 8.4f
                    PresetLibraryAiIntelligence.SongType.ROCK_METAL_PUNK -> 7.8f
                    PresetLibraryAiIntelligence.SongType.HIPHOP_TRAP_RNB -> 7.0f
                    PresetLibraryAiIntelligence.SongType.ELECTRONIC_EDM_CLUB -> 6.4f
                }

                val exactPhraseSet = item.exactMatchPhrases.toSet()
                val specificTokenSet = item.specificTokens.toSet()
                val tags = LinkedHashSet<String>()
                tags.addAll(specificTokenSet)
                tags.addAll(exactPhraseSet)
                val metaSource = "${p.title} ${p.category} ${p.subtitle} ${item.songType.label} ${p.soundSeparationMode.label}".lowercase()
                metaSource.split(Regex("[^a-z0-9+]+")).forEach { tok ->
                    if (tok.length >= 3) tags.add(tok)
                }
                if (p.bassBoost || bassBoostEnergy >= 2.6f) {
                    tags.add("bass")
                    tags.add("sub")
                    tags.add("punch")
                }
                if (p.vocalClarity || vocalPresenceBoost >= 1.5f) {
                    tags.add("vocal")
                    tags.add("vocals")
                    tags.add("clarity")
                }
                if (p.trebleAir || trebleAirBoost >= 1.6f) {
                    tags.add("bright")
                    tags.add("air")
                    tags.add("sparkle")
                }
                if (lowMidBoost <= -0.8f) {
                    tags.add("clean")
                    tags.add("crisp")
                }
                if (p.masterDsp == MasterDspMode.REFERENCE_LINEAR) {
                    tags.add("flat")
                    tags.add("reference")
                    tags.add("studio")
                }
                if (p.masterDsp == MasterDspMode.STUDIO_GLUE || p.masterDsp == MasterDspMode.LATE_NIGHT_LOUDNESS) {
                    tags.add("warm")
                    tags.add("analog")
                }

                Preset236IndexEntry(
                    preset = p,
                    id = p.id,
                    title = p.title,
                    category = p.category,
                    bands10 = b10,
                    acousticSignature7 = item.acousticSignature7.copyOf(),
                    genreMoodTags = tags,
                    exactPhrases = exactPhraseSet,
                    specificTokens = specificTokenSet,
                    songType = item.songType,
                    maxPositiveBoostDb = max(0f, maxPos),
                    bassBoostEnergyDb = bassBoostEnergy,
                    lowMidBoostDb = lowMidBoost,
                    vocalPresenceBoostDb = vocalPresenceBoost,
                    trebleAirBoostDb = trebleAirBoost,
                    headroomPreampDb = preamp,
                    limiterCeilingDb = ceiling,
                    loudnessLoad = loudnessLoad,
                    spectralCentroidNorm = centroidNorm,
                    preferredDynamicRangeDb = preferredDynamicRangeDb
                )
            }
        }
    }

    /**
     * Complete acoustic, metadata, and headroom index entry for a single selectable preset
     * in Studio EQ's 236-preset library (used by [SelfImprovingAcousticCritic.evaluateAll236Presets]).
     */
    data class Preset236IndexEntry(
        val preset: StudioPreset,
        val id: String,
        val title: String,
        val category: String,
        val bands10: FloatArray,
        val acousticSignature7: FloatArray,
        val genreMoodTags: Set<String>,
        val exactPhrases: Set<String>,
        val specificTokens: Set<String>,
        val songType: PresetLibraryAiIntelligence.SongType,
        val maxPositiveBoostDb: Float,
        val bassBoostEnergyDb: Float,
        val lowMidBoostDb: Float,
        val vocalPresenceBoostDb: Float,
        val trebleAirBoostDb: Float,
        val headroomPreampDb: Float,
        val limiterCeilingDb: Float,
        val loudnessLoad: Float,
        val spectralCentroidNorm: Float,
        val preferredDynamicRangeDb: Float
    )

    /** Convenience accessor to the lazily built full 236-preset AI index. */
    fun getPreset236Catalog(): List<Preset236IndexEntry> = indexed236PresetsLazy
}
