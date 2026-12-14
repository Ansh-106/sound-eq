package com.example.data

import com.example.dsp.DeviceMediaAgent
import com.example.model.AudioTarget
import com.example.model.BAND_FREQUENCIES
import com.example.model.BAND_FREQUENCIES_15
import com.example.model.BetaDspMode
import com.example.model.DeviceCategory100M
import com.example.model.DeviceProfile
import com.example.model.DspSource
import com.example.model.EqBandHelper
import com.example.model.EqMode
import com.example.model.MasterDspMode
import com.example.model.MasterOrbitMode
import com.example.model.MidShiftSensitivity
import com.example.model.PeqBand
import com.example.model.PeqFilterType
import com.example.model.PerAppProfileRule
import com.example.model.SoundSeparationMode
import com.example.model.SpatialRenderMode
import com.example.model.SpeakerCoordinate
import com.example.model.SpeakerNode
import com.example.model.StudioPreset
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Security-hardened atomic JSON repository (`org.json`, zero third-party heap bloat).
 *
 * Security & Resilience Guarantees:
 * - Strictly canonical-path checked against [rootDir] (blocks path traversal).
 * - Enforces file-size cap ([MAX_JSON_BYTES] = 512 KB) to prevent OOM on corrupt/tampered files.
 * - Validates and clamps every float against NaN/Infinity/out-of-range values.
 * - Uses atomic write (`tmp` -> `renameTo`) so power loss never corrupts user presets or memory.
 */
class StudioStorageRepository(private val rootDir: File) {

    data class PersistedSettings(
        val activeTarget: AudioTarget = AudioTarget.AUTO,
        val bypass: Boolean = false,
        val aiAccessEnabled: Boolean = true,
        val aiPresetsEnabled: Boolean = true,
        val aiMasterDspEnabled: Boolean = true,
        val aiIndustryRackEnabled: Boolean = true,
        val aiBetaDspEnabled: Boolean = true,
        val aiSpatial3dEnabled: Boolean = true,
        val aiFlowMapEnabled: Boolean = true,
        val aiTenBandEnabled: Boolean = true,
        val aiFifteenBandEnabled: Boolean = true,
        val aiPeqEnabled: Boolean = true,
        val aiEnhancersEnabled: Boolean = true,
        val aiSoundSeparationEnabled: Boolean = true,
        val aiSoundSeparationStrengthEnabled: Boolean = true,
        val aiLrBalanceEnabled: Boolean = true,
        val aiMsImagerEnabled: Boolean = true,
        val aiSubExciterEnabled: Boolean = true,
        val aiMultibandGlueEnabled: Boolean = true,
        val aiTruePeakLimiterEnabled: Boolean = true,
        val aiOrbitSpeedEnabled: Boolean = true,
        val aiOrbitRadiusEnabled: Boolean = true,
        val flowAiMode: Boolean = true,
        val soundSeparationEnabled: Boolean = true,
        val soundSeparationMode: SoundSeparationMode = SoundSeparationMode.AUTO_AI,
        val userOverrodeSoundSeparationMode: Boolean = false,
        val soundSeparationStrength: Float = 1.0f,
        val userOverrodeSoundSeparationStrength: Boolean = false,
        val aiAutoEqEnabled: Boolean = true,
        val autoTuneEnabled: Boolean = true,
        val clippingGuard: Boolean = true,
        val midShiftSensitivity: MidShiftSensitivity = MidShiftSensitivity.AUTO_BEAT,
        val userOverrodeMidShift: Boolean = false,
        val dolbyAtmosSynergyAuto: Boolean = false,
        val darkTheme: Boolean = true,
        val userOverrodePresets: Boolean = false,
        val userOverrodeTenBand: Boolean = false,
        val userOverrodeFifteenBand: Boolean = false,
        val userOverrodePeq: Boolean = false,
        val userOverrodeEnhancers: Boolean = false,
        val userOverrodeMasterDsp: Boolean = false,
        val userOverrodeIndustryRack: Boolean = false,
        val userOverrodeMsImager: Boolean = false,
        val userOverrodeSubExciter: Boolean = false,
        val userOverrodeMultibandGlue: Boolean = false,
        val userOverrodeTruePeakLimiter: Boolean = false,
        val userOverrodeLrBalance: Boolean = false,
        val userOverrodeBetaDsp: Boolean = false,
        val userOverrodeSpatial: Boolean = false,
        val userOverrodeStereoLayout: Boolean = false,
        val userOverrodeFlowMap: Boolean = false,
        val userOverrodeOrbitSpeed: Boolean = false,
        val userOverrodeOrbitRadius: Boolean = false,
        val lockedFlowNodes: Set<String> = emptySet(),
        val userLockedPeqBands: Set<Int> = emptySet(),
        val userPinnedBassBoost: Boolean = false,
        val userPinnedVocalClarity: Boolean = false,
        val userPinnedTrebleAir: Boolean = false,
        val userPinnedSpeakerProtection: Boolean = false,
        val dspSource: DspSource = DspSource.INDUSTRY_DSP,
        val presetOrderIds: List<String> = emptyList(),
        val hiddenBuiltInPresetIds: Set<String> = emptySet(),
        val master360OrbitEnabled: Boolean = true,
        val masterOrbitMode: MasterOrbitMode = MasterOrbitMode.AI_SMART,
        val masterOrbitSpeed: Float = 0.55f,
        val masterOrbitRadius: Float = 0.24f,
        val loudnessMatchedBypass: Boolean = true,
        val showRtaOverlay: Boolean = true,
        val perAppAutoProfilesEnabled: Boolean = true,
        val perAppProfileRules: List<PerAppProfileRule> = emptyList(),
        val manualDeviceTypeOverrides: Map<String, DeviceCategory100M> = emptyMap(),
        val customAiApiKey: String = "",
        val customAiModel: String = ByokCloudAiProvider.GEMINI.defaultModel
    )

    data class CachedSongProfile(
        val bands: List<Float>,
        val preampDb: Float,
        val masterDsp: MasterDspMode,
        val betaDsp: BetaDspMode,
        val dspSource: DspSource = DspSource.INDUSTRY_DSP,
        val label: String,
        val matchedPresetTitle: String? = null,
        val stereoLayoutName: String = "1M Stereo: Holographic Reference",
        val stereoVocalCenterFocus: Float = 0.68f,
        val spatialMode: SpatialRenderMode = SpatialRenderMode.BINAURAL,
        val spatialWidth: Float = 1.20f,
        val spatialDepth: Float = 0.45f,
        val spatialRoomSize: Float = 0.24f,
        val msImagerWidth: Float = 1.00f,
        val spatialDeHarshAmount: Float = 0.60f,
        val subExciterEnabled: Boolean = true,
        val subExciterAmount: Float = 0.50f,
        val multibandGlueEnabled: Boolean = true,
        val multibandGlueAmount: Float = 0.45f,
        val transientPunchAmount: Float = 0.50f,
        val truePeakLimiterEnabled: Boolean = true,
        val limiterCeilingDb: Float = -0.5f,
        val lrBalance: Float = 0.0f,
        val bassBoost: Boolean? = null,
        val vocalClarity: Boolean? = null,
        val trebleAir: Boolean? = null,
        val speakerProtection: Boolean? = null,
        val customRoute: List<String>? = null,
        val speakerPositions: Map<String, SpeakerCoordinate>? = null,
        val speakerNodeGains: Map<String, Float>? = null,
        val speakerNodePercentages: Map<String, Int>? = null,
        val microHaasDelayMs: Float = 0.68f,
        val phoneManifold5MPresetId: Int? = null,
        val recommendedOrbitSpeed: Float = 0.55f,
        val recommendedOrbitRadius: Float = 0.24f,
        val peqBands: List<PeqBand>? = null,
        val soundSeparationMode: SoundSeparationMode? = null,
        val soundSeparationStrength: Float? = null
    )

    data class DeviceTasteResidual(
        val bandDeltas: List<Float> = List(10) { 0f },
        val spatialWidthDelta: Float = 0f,
        val sampleCount: Int = 0,
        val trainedSepWeights: List<Float> = emptyList()
    ) {
        val hasTrainedSepWeights: Boolean
            get() = trainedSepWeights.size == 5 && trainedSepWeights.any { abs(it - 1.0f) >= 0.01f }

        val hasLearnedTaste: Boolean
            get() = (sampleCount > 0 && (
                bandDeltas.any { abs(it) >= 0.04f } ||
                    abs(spatialWidthDelta) >= 0.01f ||
                    trainedSepWeights.any { abs(it - 1.0f) >= 0.02f }
                )) || hasTrainedSepWeights
    }

    enum class ByokCloudAiProvider(
        val id: String,
        val label: String,
        val defaultModel: String
    ) {
        GEMINI("gemini", "Gemini", "gemini-2.5-flash"),
        OPENAI_COMPATIBLE("openai_compat", "OpenAI-Compat", "gpt-4o-mini");

        companion object {
            fun fromId(id: String?): ByokCloudAiProvider =
                entries.firstOrNull { it.id == id?.trim()?.lowercase(Locale.US) } ?: GEMINI
        }
    }

    data class ByokCloudAiConfig(
        val provider: ByokCloudAiProvider = ByokCloudAiProvider.GEMINI,
        val apiKey: String = "",
        val modelName: String = ByokCloudAiProvider.GEMINI.defaultModel,
        val customEndpointUrl: String = ""
    ) {
        val hasApiKey: Boolean get() = apiKey.isNotBlank()
        val maskedKey: String get() = maskApiKey(apiKey)
        val effectiveModelName: String
            get() = modelName.trim().ifBlank { provider.defaultModel }.take(80)
    }

    private val canonicalRoot: File = rootDir.canonicalFile.also { if (!it.exists()) it.mkdirs() }

    private fun safeChild(fileName: String): File {
        val candidate = File(canonicalRoot, fileName).canonicalFile
        val rootPrefix = canonicalRoot.path.let { if (it.endsWith(File.separator)) it else it + File.separator }
        if (!candidate.path.startsWith(rootPrefix)) {
            throw SecurityException("Path traversal blocked: $fileName")
        }
        return candidate
    }

    private val deviceMemoryFile get() = safeChild("device_memory.json")
    private val preferredDeviceProfilesFile get() = safeChild("preferred_device_presets.json")
    private val userPresetsFile get() = safeChild("user_presets.json")
    private val songCacheFile get() = safeChild("song_iq_cache.json")
    private val settingsFile get() = safeChild("app_settings.json")
    private val tasteResidualsFile get() = safeChild("device_taste_residuals.json")
    private val byokCloudAiFile get() = safeChild("byok_cloud_ai.json")

    @Synchronized
    fun loadDeviceMemory(
        manualOverrides: Map<String, DeviceCategory100M> = emptyMap()
    ): MutableMap<AudioTarget, DeviceProfile> {
        val map = mutableMapOf<AudioTarget, DeviceProfile>()
        for (target in AudioTarget.entries) {
            map[target] = DeviceProfile.defaultFor(target)
        }
        val text = readTextSafely(deviceMemoryFile) ?: return map
        runCatching {
            val root = JSONObject(text)
            for (target in AudioTarget.entries) {
                val obj = root.optJSONObject(target.id) ?: continue
                map[target] = jsonToDeviceProfile(obj, DeviceProfile.defaultFor(target))
            }
        }
        if (DeviceMediaAgent.sanitizeDeviceMemory(map, manualOverrides)) {
            runCatching { saveDeviceMemory(map) }
        }
        return map
    }

    @Synchronized
    fun saveDeviceMemory(memory: Map<AudioTarget, DeviceProfile>) {
        val root = JSONObject()
        for ((target, profile) in memory) {
            root.put(target.id, deviceProfileToJson(profile))
        }
        writeAtomically(deviceMemoryFile, root.toString())
    }

    @Synchronized
    fun loadPreferredDeviceProfiles(
        manualOverrides: Map<String, DeviceCategory100M> = emptyMap()
    ): MutableMap<String, DeviceProfile> {
        val map = mutableMapOf<String, DeviceProfile>()
        val text = readTextSafely(preferredDeviceProfilesFile) ?: return map
        runCatching {
            val root = JSONObject(text)
            val keys = root.keys()
            var count = 0
            while (keys.hasNext() && count < MAX_PREFERRED_DEVICE_PROFILES) {
                val key = keys.next().trim()
                val obj = root.optJSONObject(key) ?: continue
                if (key.isNotBlank()) {
                    map[key] = jsonToDeviceProfile(obj, DeviceProfile.defaultFor(AudioTarget.AUTO))
                    count++
                }
            }
        }
        if (DeviceMediaAgent.sanitizePreferredDeviceProfiles(map, manualOverrides)) {
            runCatching { savePreferredDeviceProfiles(map) }
        }
        return map
    }

    @Synchronized
    fun savePreferredDeviceProfiles(profiles: Map<String, DeviceProfile>) {
        val root = JSONObject()
        var count = 0
        for ((key, profile) in profiles) {
            if (count >= MAX_PREFERRED_DEVICE_PROFILES) break
            if (key.isNotBlank()) {
                root.put(key.take(96), deviceProfileToJson(profile))
                count++
            }
        }
        writeAtomically(preferredDeviceProfilesFile, root.toString())
    }

    @Synchronized
    fun loadSettings(): PersistedSettings {
        val text = readTextSafely(settingsFile) ?: return PersistedSettings()
        return runCatching {
            val o = JSONObject(text)
            PersistedSettings(
                activeTarget = AudioTarget.fromId(o.optString("activeTarget", "auto")),
                bypass = o.optBoolean("bypass", false),
                aiAccessEnabled = o.optBoolean("aiAccessEnabled", true),
                aiPresetsEnabled = o.optBoolean("aiPresetsEnabled", true),
                aiMasterDspEnabled = o.optBoolean("aiMasterDspEnabled", true),
                aiIndustryRackEnabled = o.optBoolean("aiIndustryRackEnabled", true),
                aiBetaDspEnabled = o.optBoolean("aiBetaDspEnabled", true),
                aiSpatial3dEnabled = o.optBoolean("aiSpatial3dEnabled", true),
                aiFlowMapEnabled = o.optBoolean("aiFlowMapEnabled", true),
                aiTenBandEnabled = o.optBoolean("aiTenBandEnabled", true),
                aiFifteenBandEnabled = o.optBoolean("aiFifteenBandEnabled", true),
                aiPeqEnabled = o.optBoolean("aiPeqEnabled", true),
                aiEnhancersEnabled = o.optBoolean("aiEnhancersEnabled", true),
                aiSoundSeparationEnabled = o.optBoolean("aiSoundSeparationEnabled", true),
                aiSoundSeparationStrengthEnabled = o.optBoolean("aiSoundSeparationStrengthEnabled", true),
                aiLrBalanceEnabled = o.optBoolean("aiLrBalanceEnabled", true),
                aiMsImagerEnabled = o.optBoolean("aiMsImagerEnabled", true),
                aiSubExciterEnabled = o.optBoolean("aiSubExciterEnabled", true),
                aiMultibandGlueEnabled = o.optBoolean("aiMultibandGlueEnabled", true),
                aiTruePeakLimiterEnabled = o.optBoolean("aiTruePeakLimiterEnabled", true),
                aiOrbitSpeedEnabled = o.optBoolean("aiOrbitSpeedEnabled", true),
                aiOrbitRadiusEnabled = o.optBoolean("aiOrbitRadiusEnabled", true),
                flowAiMode = o.optBoolean("flowAiMode", true),
                soundSeparationEnabled = o.optBoolean("soundSeparationEnabled", true),
                soundSeparationMode = SoundSeparationMode.fromId(o.optString("soundSeparationMode", SoundSeparationMode.AUTO_AI.id)),
                userOverrodeSoundSeparationMode = o.optBoolean("userOverrodeSoundSeparationMode", false),
                soundSeparationStrength = safeFloat(o.optDouble("soundSeparationStrength", 1.0), 1.0f).coerceIn(0.50f, 1.35f),
                userOverrodeSoundSeparationStrength = o.optBoolean("userOverrodeSoundSeparationStrength", false),
                aiAutoEqEnabled = o.optBoolean("aiAutoEqEnabled", true),
                autoTuneEnabled = o.optBoolean("autoTuneEnabled", true),
                clippingGuard = o.optBoolean("clippingGuard", true),
                midShiftSensitivity = MidShiftSensitivity.fromId(o.optString("midShiftSensitivity", "Auto-Beat")),
                userOverrodeMidShift = o.optBoolean("userOverrodeMidShift", false),
                dolbyAtmosSynergyAuto = o.optBoolean("dolbyAtmosSynergyAuto", false),
                darkTheme = o.optBoolean("darkTheme", true),
                userOverrodePresets = o.optBoolean("userOverrodePresets", false),
                userOverrodeTenBand = o.optBoolean("userOverrodeTenBand", false),
                userOverrodeFifteenBand = o.optBoolean("userOverrodeFifteenBand", false),
                userOverrodePeq = o.optBoolean("userOverrodePeq", false),
                userOverrodeEnhancers = o.optBoolean("userOverrodeEnhancers", false),
                userOverrodeMasterDsp = o.optBoolean("userOverrodeMasterDsp", false),
                userOverrodeIndustryRack = o.optBoolean("userOverrodeIndustryRack", false),
                userOverrodeMsImager = o.optBoolean("userOverrodeMsImager", false),
                userOverrodeSubExciter = o.optBoolean("userOverrodeSubExciter", false),
                userOverrodeMultibandGlue = o.optBoolean("userOverrodeMultibandGlue", false),
                userOverrodeTruePeakLimiter = o.optBoolean("userOverrodeTruePeakLimiter", false),
                userOverrodeLrBalance = o.optBoolean("userOverrodeLrBalance", false),
                userOverrodeBetaDsp = o.optBoolean("userOverrodeBetaDsp", false),
                userOverrodeSpatial = o.optBoolean("userOverrodeSpatial", false),
                userOverrodeStereoLayout = o.optBoolean("userOverrodeStereoLayout", false),
                userOverrodeFlowMap = o.optBoolean("userOverrodeFlowMap", false),
                userOverrodeOrbitSpeed = o.optBoolean("userOverrodeOrbitSpeed", false),
                userOverrodeOrbitRadius = o.optBoolean("userOverrodeOrbitRadius", false),
                lockedFlowNodes = o.optJSONArray("lockedFlowNodes")?.let { arr ->
                    buildSet {
                        for (i in 0 until arr.length().coerceAtMost(16)) {
                            val k = arr.optString(i)
                            if (k.isNotBlank()) add(k)
                        }
                    }
                } ?: emptySet(),
                userLockedPeqBands = o.optJSONArray("userLockedPeqBands")?.let { arr ->
                    buildSet {
                        for (i in 0 until arr.length().coerceAtMost(15)) {
                            val idx = arr.optInt(i, -1)
                            if (idx in 0..14) add(idx)
                        }
                    }
                } ?: emptySet(),
                userPinnedBassBoost = o.optBoolean("userPinnedBassBoost", false),
                userPinnedVocalClarity = o.optBoolean("userPinnedVocalClarity", false),
                userPinnedTrebleAir = o.optBoolean("userPinnedTrebleAir", false),
                userPinnedSpeakerProtection = o.optBoolean("userPinnedSpeakerProtection", false),
                dspSource = DspSource.fromId(o.optString("dspSource", DspSource.INDUSTRY_DSP.id)),
                presetOrderIds = o.optJSONArray("presetOrderIds")?.let { arr ->
                    buildList {
                        for (i in 0 until arr.length().coerceAtMost(200)) {
                            val id = arr.optString(i).trim()
                            if (id.isNotEmpty() && !contains(id)) add(id)
                        }
                    }
                } ?: emptyList(),
                hiddenBuiltInPresetIds = o.optJSONArray("hiddenBuiltInPresetIds")?.let { arr ->
                    buildSet {
                        for (i in 0 until arr.length().coerceAtMost(100)) {
                            val id = arr.optString(i).trim()
                            if (id.isNotEmpty()) add(id)
                        }
                    }
                } ?: emptySet(),
                master360OrbitEnabled = o.optBoolean("master360OrbitEnabled", true),
                masterOrbitMode = MasterOrbitMode.fromId(o.optString("masterOrbitMode", MasterOrbitMode.AI_SMART.id)),
                masterOrbitSpeed = safeFloat(o.optDouble("masterOrbitSpeed", 0.55), 0.55f).coerceIn(0.15f, 1.50f),
                masterOrbitRadius = safeFloat(o.optDouble("masterOrbitRadius", 0.24), 0.24f).coerceIn(0.08f, 0.34f),
                loudnessMatchedBypass = o.optBoolean("loudnessMatchedBypass", true),
                showRtaOverlay = o.optBoolean("showRtaOverlay", true),
                perAppAutoProfilesEnabled = o.optBoolean("perAppAutoProfilesEnabled", true),
                perAppProfileRules = o.optJSONArray("perAppProfileRules")?.let { parsePerAppRules(it) } ?: emptyList(),
                manualDeviceTypeOverrides = o.optJSONObject("manualDeviceTypeOverrides")?.let { mapObj ->
                    buildMap {
                        val keys = mapObj.keys()
                        var count = 0
                        while (keys.hasNext() && count < 64) {
                            val key = keys.next().trim().lowercase()
                            if (key.isNotEmpty()) {
                                val catId = mapObj.optInt(key, -1)
                                if (catId in 0..DeviceCategory100M.entries.lastIndex) {
                                    put(key, DeviceCategory100M.fromId(catId))
                                    count++
                                }
                            }
                        }
                    }
                } ?: emptyMap()
            )
        }.getOrDefault(PersistedSettings())
    }

    @Synchronized
    fun saveSettings(settings: PersistedSettings) {
        val o = JSONObject().apply {
            put("activeTarget", settings.activeTarget.id)
            put("bypass", settings.bypass)
            put("aiAccessEnabled", settings.aiAccessEnabled)
            put("aiPresetsEnabled", settings.aiPresetsEnabled)
            put("aiMasterDspEnabled", settings.aiMasterDspEnabled)
            put("aiIndustryRackEnabled", settings.aiIndustryRackEnabled)
            put("aiBetaDspEnabled", settings.aiBetaDspEnabled)
            put("aiSpatial3dEnabled", settings.aiSpatial3dEnabled)
            put("aiFlowMapEnabled", settings.aiFlowMapEnabled)
            put("aiTenBandEnabled", settings.aiTenBandEnabled)
            put("aiFifteenBandEnabled", settings.aiFifteenBandEnabled)
            put("aiPeqEnabled", settings.aiPeqEnabled)
            put("aiEnhancersEnabled", settings.aiEnhancersEnabled)
            put("aiSoundSeparationEnabled", settings.aiSoundSeparationEnabled)
            put("aiSoundSeparationStrengthEnabled", settings.aiSoundSeparationStrengthEnabled)
            put("aiLrBalanceEnabled", settings.aiLrBalanceEnabled)
            put("aiMsImagerEnabled", settings.aiMsImagerEnabled)
            put("aiSubExciterEnabled", settings.aiSubExciterEnabled)
            put("aiMultibandGlueEnabled", settings.aiMultibandGlueEnabled)
            put("aiTruePeakLimiterEnabled", settings.aiTruePeakLimiterEnabled)
            put("aiOrbitSpeedEnabled", settings.aiOrbitSpeedEnabled)
            put("aiOrbitRadiusEnabled", settings.aiOrbitRadiusEnabled)
            put("flowAiMode", settings.flowAiMode)
            put("soundSeparationEnabled", settings.soundSeparationEnabled)
            put("soundSeparationMode", settings.soundSeparationMode.id)
            put("userOverrodeSoundSeparationMode", settings.userOverrodeSoundSeparationMode)
            put("soundSeparationStrength", safeJsonDouble(settings.soundSeparationStrength, 0.50f, 1.35f, 1.0f))
            put("userOverrodeSoundSeparationStrength", settings.userOverrodeSoundSeparationStrength)
            put("aiAutoEqEnabled", settings.aiAutoEqEnabled)
            put("autoTuneEnabled", settings.autoTuneEnabled)
            put("clippingGuard", settings.clippingGuard)
            put("midShiftSensitivity", settings.midShiftSensitivity.id)
            put("userOverrodeMidShift", settings.userOverrodeMidShift)
            put("dolbyAtmosSynergyAuto", settings.dolbyAtmosSynergyAuto)
            put("darkTheme", settings.darkTheme)
            put("userOverrodePresets", settings.userOverrodePresets)
            put("userOverrodeTenBand", settings.userOverrodeTenBand)
            put("userOverrodeFifteenBand", settings.userOverrodeFifteenBand)
            put("userOverrodePeq", settings.userOverrodePeq)
            put("userOverrodeEnhancers", settings.userOverrodeEnhancers)
            put("userOverrodeMasterDsp", settings.userOverrodeMasterDsp)
            put("userOverrodeIndustryRack", settings.userOverrodeIndustryRack)
            put("userOverrodeMsImager", settings.userOverrodeMsImager)
            put("userOverrodeSubExciter", settings.userOverrodeSubExciter)
            put("userOverrodeMultibandGlue", settings.userOverrodeMultibandGlue)
            put("userOverrodeTruePeakLimiter", settings.userOverrodeTruePeakLimiter)
            put("userOverrodeLrBalance", settings.userOverrodeLrBalance)
            put("userOverrodeBetaDsp", settings.userOverrodeBetaDsp)
            put("userOverrodeSpatial", settings.userOverrodeSpatial)
            put("userOverrodeStereoLayout", settings.userOverrodeStereoLayout)
            put("userOverrodeFlowMap", settings.userOverrodeFlowMap)
            put("userOverrodeOrbitSpeed", settings.userOverrodeOrbitSpeed)
            put("userOverrodeOrbitRadius", settings.userOverrodeOrbitRadius)
            put("lockedFlowNodes", JSONArray(settings.lockedFlowNodes.take(16)))
            put("userLockedPeqBands", JSONArray(settings.userLockedPeqBands.filter { it in 0..14 }.sorted().take(15)))
            put("userPinnedBassBoost", settings.userPinnedBassBoost)
            put("userPinnedVocalClarity", settings.userPinnedVocalClarity)
            put("userPinnedTrebleAir", settings.userPinnedTrebleAir)
            put("userPinnedSpeakerProtection", settings.userPinnedSpeakerProtection)
            put("dspSource", settings.dspSource.id)
            put("presetOrderIds", JSONArray(settings.presetOrderIds.take(200)))
            put("hiddenBuiltInPresetIds", JSONArray(settings.hiddenBuiltInPresetIds.take(100)))
            put("master360OrbitEnabled", settings.master360OrbitEnabled)
            put("masterOrbitMode", settings.masterOrbitMode.id)
            put("masterOrbitSpeed", safeJsonDouble(settings.masterOrbitSpeed, 0.15f, 1.50f, 0.55f))
            put("masterOrbitRadius", safeJsonDouble(settings.masterOrbitRadius, 0.08f, 0.34f, 0.24f))
            put("loudnessMatchedBypass", settings.loudnessMatchedBypass)
            put("showRtaOverlay", settings.showRtaOverlay)
            put("perAppAutoProfilesEnabled", settings.perAppAutoProfilesEnabled)
            put("perAppProfileRules", serializePerAppRules(settings.perAppProfileRules))
            put("manualDeviceTypeOverrides", JSONObject().apply {
                var count = 0
                settings.manualDeviceTypeOverrides.forEach { (k, v) ->
                    val norm = k.trim().lowercase()
                    if (norm.isNotEmpty() && count < 64) {
                        put(norm, v.id)
                        count++
                    }
                }
            })
        }
        writeAtomically(settingsFile, o.toString())
    }

    @Synchronized
    fun loadUserPresets(): List<StudioPreset> {
        val text = readTextSafely(userPresetsFile) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(text)
            val count = arr.length().coerceAtMost(MAX_USER_PRESETS)
            List(count) { idx ->
                val o = arr.getJSONObject(idx)
                StudioPreset(
                    id = o.optString("id", "user_$idx").take(64),
                    title = o.optString("title", "Custom Preset").take(40),
                    subtitle = o.optString("subtitle", "User Saved Profile").take(80),
                    category = "User",
                    bands = jsonArrayToFloatList(o.optJSONArray("bands"), List(10) { 0f }),
                    preampDb = safeFloat(o.optDouble("preampDb", -1.0), -1.0f).coerceIn(-2.0f, 0.0f),
                    bassBoost = o.optBoolean("bassBoost", false),
                    vocalClarity = o.optBoolean("vocalClarity", false),
                    trebleAir = o.optBoolean("trebleAir", false),
                    speakerProtection = o.optBoolean("speakerProtection", true),
                    masterDsp = MasterDspMode.fromId(o.optInt("masterDsp", 0)),
                    betaDsp = BetaDspMode.fromId(o.optInt("betaDsp", 0)),
                    isUserPreset = true,
                    spatialMode = if (o.has("spatialMode")) SpatialRenderMode.fromId(o.optString("spatialMode")) else null,
                    spatialWidth = if (o.has("spatialWidth")) safeFloat(o.optDouble("spatialWidth", 1.18), 1.18f).coerceIn(0.5f, 2.0f) else null,
                    spatialDepth = if (o.has("spatialDepth")) safeFloat(o.optDouble("spatialDepth", 0.45), 0.45f).coerceIn(0f, 1f) else null,
                    spatialRoomSize = if (o.has("spatialRoomSize")) safeFloat(o.optDouble("spatialRoomSize", 0.24), 0.24f).coerceIn(0f, 1f) else null,
                    msImagerWidth = if (o.has("msImagerWidth")) safeFloat(o.optDouble("msImagerWidth", 1.12), 1.12f).coerceIn(0.5f, 2.0f) else null,
                    stereoVocalCenterFocus = if (o.has("stereoVocalCenterFocus")) safeFloat(o.optDouble("stereoVocalCenterFocus", 0.68), 0.68f).coerceIn(0f, 1f) else null,
                    stereoLayoutName = if (o.has("stereoLayoutName")) o.optString("stereoLayoutName").take(64) else null,
                    eqMode = if (o.has("eqMode")) EqMode.fromId(o.optString("eqMode")) else null,
                    bands15 = o.optJSONArray("bands15")?.let { jsonArrayToFloatListSized(it, 15) },
                    peqBands = o.optJSONArray("peqBands")?.let { parsePeqBands(it) }
                )
            }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun saveUserPresets(presets: List<StudioPreset>) {
        val arr = JSONArray()
        for (p in presets.take(MAX_USER_PRESETS)) {
            arr.put(
                JSONObject().apply {
                    put("id", p.id.take(64))
                    put("title", p.title.take(40))
                    put("subtitle", p.subtitle.take(80))
                    put("bands", floatListToJsonArray(p.bands))
                    put("preampDb", safeJsonDouble(p.preampDb, -2.0f, 0.0f, -1.0f))
                    put("bassBoost", p.bassBoost)
                    put("vocalClarity", p.vocalClarity)
                    put("trebleAir", p.trebleAir)
                    put("speakerProtection", p.speakerProtection)
                    put("masterDsp", p.masterDsp.id)
                    put("betaDsp", p.betaDsp.id)
                    p.spatialMode?.let { put("spatialMode", it.id) }
                    p.spatialWidth?.let { put("spatialWidth", safeJsonDouble(it, 0.5f, 2.0f, 1.18f)) }
                    p.spatialDepth?.let { put("spatialDepth", safeJsonDouble(it, 0f, 1f, 0.45f)) }
                    p.spatialRoomSize?.let { put("spatialRoomSize", safeJsonDouble(it, 0f, 1f, 0.24f)) }
                    p.msImagerWidth?.let { put("msImagerWidth", safeJsonDouble(it, 0.5f, 2.0f, 1.12f)) }
                    p.stereoVocalCenterFocus?.let { put("stereoVocalCenterFocus", safeJsonDouble(it, 0f, 1f, 0.68f)) }
                    p.stereoLayoutName?.let { put("stereoLayoutName", it.take(64)) }
                    p.eqMode?.let { put("eqMode", it.id) }
                    p.bands15?.let { put("bands15", floatListToJsonArraySized(it, 15)) }
                    p.peqBands?.let { put("peqBands", serializePeqBands(it)) }
                }
            )
        }
        writeAtomically(userPresetsFile, arr.toString())
    }

    @Synchronized
    fun getCachedSongProfile(key: String): CachedSongProfile? {
        val text = readTextSafely(songCacheFile) ?: return null
        return runCatching {
            val root = JSONObject(text)
            val o = root.optJSONObject(key) ?: return null
            CachedSongProfile(
                bands = jsonArrayToFloatList(o.optJSONArray("bands"), List(10) { 0f }),
                preampDb = safeFloat(o.optDouble("preampDb", -1.0), -1.0f).coerceIn(-2.0f, 0.0f),
                masterDsp = MasterDspMode.fromId(o.optInt("masterDsp", 0)),
                betaDsp = BetaDspMode.fromId(o.optInt("betaDsp", 0)),
                dspSource = DspSource.fromId(o.optString("dspSource", DspSource.INDUSTRY_DSP.id)),
                label = o.optString("label", "Song IQ Cached").take(64),
                matchedPresetTitle = o.optString("matchedPresetTitle", "").ifBlank { null }?.take(48),
                stereoLayoutName = o.optString("stereoLayoutName", "1M Stereo: Holographic Reference").take(64),
                stereoVocalCenterFocus = safeFloat(o.optDouble("stereoVocalCenterFocus", 0.68), 0.68f).coerceIn(0f, 1f),
                spatialMode = SpatialRenderMode.fromId(o.optString("spatialMode", SpatialRenderMode.BINAURAL.id)),
                spatialWidth = safeFloat(o.optDouble("spatialWidth", 1.20), 1.20f).coerceIn(0.5f, 2.0f),
                spatialDepth = safeFloat(o.optDouble("spatialDepth", 0.45), 0.45f).coerceIn(0f, 1f),
                spatialRoomSize = safeFloat(o.optDouble("spatialRoomSize", 0.24), 0.24f).coerceIn(0f, 1f),
                msImagerWidth = safeFloat(o.optDouble("msImagerWidth", 1.00), 1.00f).coerceIn(0.6f, 1.5f),
                spatialDeHarshAmount = safeFloat(o.optDouble("spatialDeHarshAmount", 0.60), 0.60f).coerceIn(0f, 1f),
                subExciterEnabled = o.optBoolean("subExciterEnabled", true),
                subExciterAmount = safeFloat(o.optDouble("subExciterAmount", 0.50), 0.50f).coerceIn(0f, 1f),
                multibandGlueEnabled = o.optBoolean("multibandGlueEnabled", true),
                multibandGlueAmount = safeFloat(o.optDouble("multibandGlueAmount", 0.45), 0.45f).coerceIn(0f, 1f),
                transientPunchAmount = safeFloat(o.optDouble("transientPunchAmount", 0.50), 0.50f).coerceIn(0f, 1f),
                truePeakLimiterEnabled = o.optBoolean("truePeakLimiterEnabled", true),
                limiterCeilingDb = safeFloat(o.optDouble("limiterCeilingDb", -0.5), -0.5f).coerceIn(-2.0f, -0.1f),
                lrBalance = safeFloat(o.optDouble("lrBalance", 0.0), 0.0f).coerceIn(-0.06f, 0.06f),
                bassBoost = if (o.has("bassBoost")) o.optBoolean("bassBoost") else null,
                vocalClarity = if (o.has("vocalClarity")) o.optBoolean("vocalClarity") else null,
                trebleAir = if (o.has("trebleAir")) o.optBoolean("trebleAir") else null,
                speakerProtection = if (o.has("speakerProtection")) o.optBoolean("speakerProtection") else null,
                customRoute = o.optJSONArray("customRoute")?.let { arr ->
                    List(arr.length().coerceAtMost(16)) { arr.optString(it) }.filter { it.isNotBlank() }
                },
                speakerPositions = o.optJSONObject("speakerPositions")?.let { parseSpeakerPositions(it) },
                speakerNodeGains = o.optJSONObject("speakerNodeGains")?.let { parseSpeakerNodeGains(it) },
                speakerNodePercentages = o.optJSONObject("speakerNodePercentages")?.let { parseSpeakerNodePercentages(it) },
                microHaasDelayMs = safeFloat(o.optDouble("microHaasDelayMs", 0.68), 0.68f).coerceIn(0.35f, 1.15f),
                phoneManifold5MPresetId = if (o.has("phoneManifold5MPresetId")) o.optInt("phoneManifold5MPresetId") else null,
                recommendedOrbitSpeed = safeFloat(o.optDouble("recommendedOrbitSpeed", 0.55), 0.55f).coerceIn(0.15f, 1.50f),
                recommendedOrbitRadius = safeFloat(o.optDouble("recommendedOrbitRadius", 0.24), 0.24f).coerceIn(0.08f, 0.34f),
                peqBands = o.optJSONArray("peqBands")?.let { arr ->
                    parsePeqBands(arr).takeIf { it.isNotEmpty() }
                },
                soundSeparationMode = if (o.has("soundSeparationMode")) {
                    SoundSeparationMode.fromId(o.optString("soundSeparationMode", ""))
                } else {
                    null
                },
                soundSeparationStrength = if (o.has("soundSeparationStrength")) {
                    safeFloat(o.optDouble("soundSeparationStrength", 1.0), 1.0f).coerceIn(0.65f, 1.30f)
                } else {
                    null
                }
            )
        }.getOrNull()
    }

    @Synchronized
    fun putCachedSongProfile(
        key: String,
        profile: CachedSongProfile,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val safeKey = key.take(160)
        val root = readTextSafely(songCacheFile)?.let {
            runCatching { JSONObject(it) }.getOrNull()
        } ?: JSONObject()

        while (root.length() >= MAX_SONG_CACHE_ENTRIES && !root.has(safeKey)) {
            var oldestKey: String? = null
            var oldestTs = Long.MAX_VALUE
            val keys = root.keys()
            while (keys.hasNext()) {
                val candidateKey = keys.next()
                val candidateTs = root.optJSONObject(candidateKey)?.optLong("updatedAt", Long.MIN_VALUE)
                    ?: Long.MIN_VALUE
                if (oldestKey == null || candidateTs < oldestTs) {
                    oldestTs = candidateTs
                    oldestKey = candidateKey
                }
            }
            if (oldestKey != null) {
                root.remove(oldestKey)
            } else {
                break
            }
        }

        root.put(
            safeKey,
            JSONObject().apply {
                put("updatedAt", nowMs)
                put("bands", floatListToJsonArray(profile.bands))
                put("preampDb", safeJsonDouble(profile.preampDb, -2.0f, 0.0f, -1.0f))
                put("masterDsp", profile.masterDsp.id)
                put("betaDsp", profile.betaDsp.id)
                put("dspSource", profile.dspSource.id)
                put("label", profile.label.take(64))
                profile.matchedPresetTitle?.let { put("matchedPresetTitle", it.take(48)) }
                put("stereoLayoutName", profile.stereoLayoutName.take(64))
                put("stereoVocalCenterFocus", safeJsonDouble(profile.stereoVocalCenterFocus, 0f, 1f, 0.68f))
                put("spatialMode", profile.spatialMode.id)
                put("spatialWidth", safeJsonDouble(profile.spatialWidth, 0.5f, 2.0f, 1.20f))
                put("spatialDepth", safeJsonDouble(profile.spatialDepth, 0f, 1f, 0.45f))
                put("spatialRoomSize", safeJsonDouble(profile.spatialRoomSize, 0f, 1f, 0.24f))
                put("msImagerWidth", safeJsonDouble(profile.msImagerWidth, 0.6f, 1.5f, 1.00f))
                put("spatialDeHarshAmount", safeJsonDouble(profile.spatialDeHarshAmount, 0f, 1f, 0.60f))
                put("subExciterEnabled", profile.subExciterEnabled)
                put("subExciterAmount", safeJsonDouble(profile.subExciterAmount, 0f, 1f, 0.50f))
                put("multibandGlueEnabled", profile.multibandGlueEnabled)
                put("multibandGlueAmount", safeJsonDouble(profile.multibandGlueAmount, 0f, 1f, 0.45f))
                put("transientPunchAmount", safeJsonDouble(profile.transientPunchAmount, 0f, 1f, 0.50f))
                put("truePeakLimiterEnabled", profile.truePeakLimiterEnabled)
                put("limiterCeilingDb", safeJsonDouble(profile.limiterCeilingDb, -2.0f, -0.1f, -0.5f))
                put("lrBalance", safeJsonDouble(profile.lrBalance, -0.06f, 0.06f, 0.0f))
                profile.bassBoost?.let { put("bassBoost", it) }
                profile.vocalClarity?.let { put("vocalClarity", it) }
                profile.trebleAir?.let { put("trebleAir", it) }
                profile.speakerProtection?.let { put("speakerProtection", it) }
                profile.customRoute?.let { put("customRoute", JSONArray(it.take(16))) }
                profile.speakerPositions?.let { put("speakerPositions", serializeSpeakerPositions(it)) }
                profile.speakerNodeGains?.let { put("speakerNodeGains", serializeSpeakerNodeGains(it)) }
                profile.speakerNodePercentages?.let { put("speakerNodePercentages", serializeSpeakerNodePercentages(it)) }
                put("microHaasDelayMs", safeJsonDouble(profile.microHaasDelayMs, 0.35f, 1.15f, 0.68f))
                profile.phoneManifold5MPresetId?.let { put("phoneManifold5MPresetId", it) }
                put("recommendedOrbitSpeed", safeJsonDouble(profile.recommendedOrbitSpeed, 0.15f, 1.50f, 0.55f))
                put("recommendedOrbitRadius", safeJsonDouble(profile.recommendedOrbitRadius, 0.08f, 0.34f, 0.24f))
                profile.peqBands?.takeIf { it.isNotEmpty() }?.let { put("peqBands", serializePeqBands(it)) }
                profile.soundSeparationMode?.let { put("soundSeparationMode", it.id) }
                profile.soundSeparationStrength?.let {
                    if (it.isFinite()) {
                        put("soundSeparationStrength", it.coerceIn(0.65f, 1.30f).toDouble())
                    }
                }
            }
        )
        writeAtomically(songCacheFile, root.toString())
    }

    private fun deviceProfileToJson(p: DeviceProfile): JSONObject = JSONObject().apply {
        put("profileName", p.profileName.take(64))
        put("bands", floatListToJsonArray(p.bands))
        put("preampDb", safeJsonDouble(p.preampDb, -2.0f, 0.0f, -1.0f))
        put("bassBoost", p.bassBoost)
        put("vocalClarity", p.vocalClarity)
        put("trebleAir", p.trebleAir)
        put("speakerProtection", p.speakerProtection)
        put("spatializerEnabled", p.spatializerEnabled)
        put("spatialWidth", safeJsonDouble(p.spatialWidth, 0.5f, 2.0f, 1.18f))
        put("spatialDepth", safeJsonDouble(p.spatialDepth, 0f, 1f, 0.45f))
        put("spatialRoomSize", safeJsonDouble(p.spatialRoomSize, 0f, 1f, 0.24f))
        put("spatialMode", p.spatialMode.id)
        put("stereoLayoutName", p.stereoLayoutName.take(64))
        put("stereoVocalCenterFocus", safeJsonDouble(p.stereoVocalCenterFocus, 0f, 1f, 0.68f))
        put("subMonoCutoffHz", p.subMonoCutoffHz.coerceIn(120, 150))
        put("spatialDeHarshAmount", safeJsonDouble(p.spatialDeHarshAmount, 0f, 1f, 0.60f))
        put("masterDsp", p.masterDsp.id)
        put("betaDsp", p.betaDsp.id)
        put("msImagerEnabled", p.msImagerEnabled)
        put("msImagerWidth", safeJsonDouble(p.msImagerWidth, 0.6f, 1.5f, 1.00f))
        put("subExciterEnabled", p.subExciterEnabled)
        put("subExciterAmount", safeJsonDouble(p.subExciterAmount, 0f, 1f, 0.50f))
        put("multibandGlueEnabled", p.multibandGlueEnabled)
        put("multibandGlueAmount", safeJsonDouble(p.multibandGlueAmount, 0f, 1f, 0.45f))
        put("transientPunchAmount", safeJsonDouble(p.transientPunchAmount, 0f, 1f, 0.50f))
        put("truePeakLimiterEnabled", p.truePeakLimiterEnabled)
        put("limiterCeilingDb", safeJsonDouble(p.limiterCeilingDb, -2.0f, -0.1f, -0.5f))
        put("lrBalance", safeJsonDouble(p.lrBalance, -1f, 1f, 0f))
        put("customRoute", JSONArray(p.customRoute.take(16)))
        put("speakerPositions", serializeSpeakerPositions(p.speakerPositions))
        put("speakerNodeGains", serializeSpeakerNodeGains(p.speakerNodeGains))
        put("speakerNodePercentages", serializeSpeakerNodePercentages(p.speakerNodePercentages))
        put("microHaasDelayMs", safeJsonDouble(p.microHaasDelayMs, 0.35f, 1.15f, 0.68f))
        p.phoneManifold5MPresetId?.let { put("phoneManifold5MPresetId", it) }
        put("eqMode", p.eqMode.id)
        put("bands15", floatListToJsonArraySized(p.bands15, 15))
        put("peqBands", serializePeqBands(p.peqBands))
        put("soundSeparationEnabled", p.soundSeparationEnabled)
        put("soundSeparationMode", p.soundSeparationMode.id)
        put("resolvedAutoSeparationMode", p.resolvedAutoSeparationMode.id)
        put("soundSeparationStrength", safeJsonDouble(p.soundSeparationStrength, 0.50f, 1.35f, 1.0f))
    }

    private fun jsonToDeviceProfile(o: JSONObject, fallback: DeviceProfile): DeviceProfile {
        val routeArr = o.optJSONArray("customRoute")
        val customRoute = if (routeArr != null) {
            List(routeArr.length().coerceAtMost(16)) { routeArr.optString(it) }
                .filter { it.isNotBlank() }
        } else {
            fallback.customRoute
        }
        val posObj = o.optJSONObject("speakerPositions")
        val speakerPositions = if (posObj != null) {
            parseSpeakerPositions(posObj)
        } else {
            fallback.speakerPositions
        }
        val gainObj = o.optJSONObject("speakerNodeGains")
        val speakerNodeGains = if (gainObj != null) {
            parseSpeakerNodeGains(gainObj)
        } else {
            fallback.speakerNodeGains
        }
        val pctObj = o.optJSONObject("speakerNodePercentages")
        val speakerNodePercentages = if (pctObj != null) {
            parseSpeakerNodePercentages(pctObj)
        } else {
            fallback.speakerNodePercentages
        }
        val loadedBands10 = jsonArrayToFloatList(o.optJSONArray("bands"), fallback.bands)
        val loadedBands15 = o.optJSONArray("bands15")?.let { jsonArrayToFloatListSized(it, 15) }
            ?: EqBandHelper.resample10To15(loadedBands10)
        val loadedPeqBands = o.optJSONArray("peqBands")?.let { parsePeqBands(it) }
            ?: EqBandHelper.defaultPeqBandsFrom(loadedBands10)
        return DeviceProfile(
            profileName = o.optString("profileName", fallback.profileName).take(64),
            bands = loadedBands10,
            preampDb = safeFloat(o.optDouble("preampDb", fallback.preampDb.toDouble()), fallback.preampDb).coerceIn(-2.0f, 0.0f),
            bassBoost = o.optBoolean("bassBoost", fallback.bassBoost),
            vocalClarity = o.optBoolean("vocalClarity", fallback.vocalClarity),
            trebleAir = o.optBoolean("trebleAir", fallback.trebleAir),
            speakerProtection = o.optBoolean("speakerProtection", fallback.speakerProtection),
            spatializerEnabled = o.optBoolean("spatializerEnabled", fallback.spatializerEnabled),
            spatialWidth = safeFloat(o.optDouble("spatialWidth", fallback.spatialWidth.toDouble()), fallback.spatialWidth).coerceIn(0.5f, 2.0f),
            spatialDepth = safeFloat(o.optDouble("spatialDepth", fallback.spatialDepth.toDouble()), fallback.spatialDepth).coerceIn(0f, 1f),
            spatialRoomSize = safeFloat(o.optDouble("spatialRoomSize", fallback.spatialRoomSize.toDouble()), fallback.spatialRoomSize).coerceIn(0f, 1f),
            spatialMode = SpatialRenderMode.fromId(o.optString("spatialMode", fallback.spatialMode.id)),
            stereoLayoutName = o.optString("stereoLayoutName", fallback.stereoLayoutName).take(64),
            stereoVocalCenterFocus = safeFloat(o.optDouble("stereoVocalCenterFocus", fallback.stereoVocalCenterFocus.toDouble()), fallback.stereoVocalCenterFocus).coerceIn(0f, 1f),
            subMonoCutoffHz = o.optInt("subMonoCutoffHz", fallback.subMonoCutoffHz).coerceIn(120, 150),
            spatialDeHarshAmount = safeFloat(o.optDouble("spatialDeHarshAmount", fallback.spatialDeHarshAmount.toDouble()), fallback.spatialDeHarshAmount).coerceIn(0f, 1f),
            masterDsp = MasterDspMode.fromId(o.optInt("masterDsp", fallback.masterDsp.id)),
            betaDsp = BetaDspMode.fromId(o.optInt("betaDsp", fallback.betaDsp.id)),
            msImagerEnabled = o.optBoolean("msImagerEnabled", fallback.msImagerEnabled),
            msImagerWidth = safeFloat(o.optDouble("msImagerWidth", fallback.msImagerWidth.toDouble()), fallback.msImagerWidth).coerceIn(0.6f, 1.5f),
            subExciterEnabled = o.optBoolean("subExciterEnabled", fallback.subExciterEnabled),
            subExciterAmount = safeFloat(o.optDouble("subExciterAmount", fallback.subExciterAmount.toDouble()), fallback.subExciterAmount).coerceIn(0f, 1f),
            multibandGlueEnabled = o.optBoolean("multibandGlueEnabled", fallback.multibandGlueEnabled),
            multibandGlueAmount = safeFloat(o.optDouble("multibandGlueAmount", fallback.multibandGlueAmount.toDouble()), fallback.multibandGlueAmount).coerceIn(0f, 1f),
            transientPunchAmount = safeFloat(o.optDouble("transientPunchAmount", fallback.transientPunchAmount.toDouble()), fallback.transientPunchAmount).coerceIn(0f, 1f),
            truePeakLimiterEnabled = o.optBoolean("truePeakLimiterEnabled", fallback.truePeakLimiterEnabled),
            limiterCeilingDb = safeFloat(o.optDouble("limiterCeilingDb", fallback.limiterCeilingDb.toDouble()), fallback.limiterCeilingDb).coerceIn(-2.0f, -0.1f),
            lrBalance = safeFloat(o.optDouble("lrBalance", fallback.lrBalance.toDouble()), fallback.lrBalance).coerceIn(-1f, 1f),
            customRoute = customRoute,
            speakerPositions = speakerPositions,
            speakerNodeGains = speakerNodeGains,
            speakerNodePercentages = speakerNodePercentages,
            microHaasDelayMs = safeFloat(o.optDouble("microHaasDelayMs", fallback.microHaasDelayMs.toDouble()), fallback.microHaasDelayMs).coerceIn(0.35f, 1.15f),
            phoneManifold5MPresetId = if (o.has("phoneManifold5MPresetId")) o.optInt("phoneManifold5MPresetId") else fallback.phoneManifold5MPresetId,
            eqMode = EqMode.fromId(o.optString("eqMode", fallback.eqMode.id)),
            bands15 = loadedBands15,
            peqBands = loadedPeqBands,
            soundSeparationEnabled = o.optBoolean("soundSeparationEnabled", fallback.soundSeparationEnabled),
            soundSeparationMode = SoundSeparationMode.fromId(o.optString("soundSeparationMode", fallback.soundSeparationMode.id)),
            resolvedAutoSeparationMode = SoundSeparationMode.fromId(o.optString("resolvedAutoSeparationMode", fallback.resolvedAutoSeparationMode.id)),
            soundSeparationStrength = safeFloat(o.optDouble("soundSeparationStrength", fallback.soundSeparationStrength.toDouble()), fallback.soundSeparationStrength).coerceIn(0.50f, 1.35f)
        )
    }

    private fun serializeSpeakerPositions(positions: Map<String, SpeakerCoordinate>): JSONObject = JSONObject().apply {
        for (node in SpeakerNode.entries) {
            val coord = positions[node.key] ?: continue
            put(
                node.key,
                JSONArray().apply {
                    put(safeJsonDouble(coord.x, 0.08f, 0.92f, 0.50f))
                    put(safeJsonDouble(coord.y, 0.08f, 0.92f, 0.50f))
                }
            )
        }
    }

    private fun parseSpeakerPositions(posObj: JSONObject): Map<String, SpeakerCoordinate> {
        val defaults = SpeakerNode.defaultNormalizedPositions()
        return buildMap {
            for (node in SpeakerNode.entries) {
                val def = defaults[node.key] ?: SpeakerCoordinate(0.5f, 0.5f)
                val pairArr = posObj.optJSONArray(node.key)
                if (pairArr != null && pairArr.length() >= 2) {
                    val nx = safeFloat(pairArr.optDouble(0, def.x.toDouble()), def.x).coerceIn(0.08f, 0.92f)
                    val ny = safeFloat(pairArr.optDouble(1, def.y.toDouble()), def.y).coerceIn(0.08f, 0.92f)
                    put(node.key, SpeakerCoordinate(nx, ny))
                } else {
                    put(node.key, def)
                }
            }
        }
    }

    private fun serializeSpeakerNodeGains(gains: Map<String, Float>): JSONObject = JSONObject().apply {
        for (node in SpeakerNode.entries) {
            val g = gains[node.key] ?: 1.0f
            put(node.key, (if (g.isFinite()) g.coerceIn(0.0f, 1.4f) else 1.0f).toDouble())
        }
    }

    private fun parseSpeakerNodeGains(gainObj: JSONObject): Map<String, Float> {
        return buildMap {
            for (node in SpeakerNode.entries) {
                val g = safeFloat(gainObj.optDouble(node.key, 1.0), 1.0f).coerceIn(0.0f, 1.4f)
                put(node.key, g)
            }
        }
    }

    private fun serializeSpeakerNodePercentages(percentages: Map<String, Int>): JSONObject = JSONObject().apply {
        for (node in SpeakerNode.entries) {
            val pct = percentages[node.key] ?: 85
            put(node.key, pct.coerceIn(0, 100))
        }
    }

    private fun parseSpeakerNodePercentages(pctObj: JSONObject): Map<String, Int> {
        val defaults = SpeakerNode.defaultNodePercentages()
        return buildMap {
            for (node in SpeakerNode.entries) {
                val def = defaults[node.key] ?: 85
                put(node.key, pctObj.optInt(node.key, def).coerceIn(0, 100))
            }
        }
    }

    private fun safeFloat(v: Double, fallback: Float): Float =
        if (v.isFinite()) v.toFloat() else fallback

    private fun safeJsonDouble(v: Float, minV: Float, maxV: Float, fallback: Float): Double =
        (if (v.isFinite()) v else fallback).coerceIn(minV, maxV).toDouble()

    private fun floatListToJsonArray(list: List<Float>): JSONArray = JSONArray().apply {
        for (i in 0 until 10) {
            val v = list.getOrElse(i) { 0f }
            put((if (v.isFinite()) v.coerceIn(-12f, 12f) else 0f).toDouble())
        }
    }

    private fun jsonArrayToFloatList(arr: JSONArray?, fallback: List<Float>): List<Float> {
        if (arr == null || arr.length() != 10) return fallback
        return List(10) { idx ->
            safeFloat(arr.optDouble(idx, fallback[idx].toDouble()), fallback[idx]).coerceIn(-12f, 12f)
        }
    }

    private fun floatListToJsonArraySized(list: List<Float>, size: Int): JSONArray = JSONArray().apply {
        for (i in 0 until size) {
            val v = list.getOrElse(i) { 0f }
            put((if (v.isFinite()) v.coerceIn(-12f, 12f) else 0f).toDouble())
        }
    }

    private fun jsonArrayToFloatListSized(arr: JSONArray, size: Int): List<Float> =
        List(size) { idx ->
            safeFloat(arr.optDouble(idx, 0.0), 0f).coerceIn(-12f, 12f)
        }

    private fun serializePeqBands(bands: List<PeqBand>): JSONArray = JSONArray().apply {
        for (b in bands.take(15)) {
            put(
                JSONObject().apply {
                    put("centerHz", b.centerHz.coerceIn(20, 20000))
                    put("gainDb", (if (b.gainDb.isFinite()) b.gainDb.coerceIn(-12f, 12f) else 0f).toDouble())
                    put("q", (if (b.q.isFinite()) b.q.coerceIn(0.30f, 8.0f) else 1.41f).toDouble())
                    put("filterType", b.filterType.id)
                    put("enabled", b.enabled)
                }
            )
        }
    }

    private fun parsePeqBands(arr: JSONArray): List<PeqBand> {
        val parsed = buildList {
            for (i in 0 until arr.length().coerceAtMost(15)) {
                val o = arr.optJSONObject(i) ?: continue
                add(
                    PeqBand(
                        centerHz = o.optInt("centerHz", BAND_FREQUENCIES.getOrElse(i) { 1000 }).coerceIn(20, 20000),
                        gainDb = safeFloat(o.optDouble("gainDb", 0.0), 0f).coerceIn(-12f, 12f),
                        q = safeFloat(o.optDouble("q", 1.41), 1.41f).coerceIn(0.30f, 8.0f),
                        filterType = PeqFilterType.fromId(o.optString("filterType", "peak")),
                        enabled = o.optBoolean("enabled", true)
                    )
                )
            }
        }
        return if (parsed.isEmpty()) EqBandHelper.defaultPeqBandsFrom(List(10) { 0f }) else parsed
    }

    private fun serializePerAppRules(rules: List<PerAppProfileRule>): JSONArray = JSONArray().apply {
        for (r in rules.take(MAX_PER_APP_RULES)) {
            put(
                JSONObject().apply {
                    put("packageName", r.packageName.take(128))
                    put("appLabel", r.appLabel.take(48))
                    put("presetIdOrMode", r.presetIdOrMode.take(64))
                    put("displayLabel", r.displayLabel.take(64))
                }
            )
        }
    }

    private fun parsePerAppRules(arr: JSONArray): List<PerAppProfileRule> = buildList {
        for (i in 0 until arr.length().coerceAtMost(MAX_PER_APP_RULES)) {
            val o = arr.optJSONObject(i) ?: continue
            val pkg = o.optString("packageName", "").trim().take(128)
            val targetId = o.optString("presetIdOrMode", "").trim().take(64)
            if (pkg.isNotEmpty() && targetId.isNotEmpty()) {
                add(
                    PerAppProfileRule(
                        packageName = pkg,
                        appLabel = o.optString("appLabel", pkg).take(48),
                        presetIdOrMode = targetId,
                        displayLabel = o.optString("displayLabel", targetId).take(64)
                    )
                )
            }
        }
    }

    @Synchronized
    fun loadTasteResiduals(): Map<String, DeviceTasteResidual> {
        val file = tasteResidualsFile
        if (!file.exists() || file.length() > MAX_TASTE_RESIDUAL_BYTES) return emptyMap()
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            val devicesObj = root.optJSONObject("d") ?: return@runCatching emptyMap()
            val out = LinkedHashMap<String, DeviceTasteResidual>()
            val keys = devicesObj.keys()
            while (keys.hasNext() && out.size < MAX_TASTE_DEVICES) {
                val devKey = keys.next().trim().take(48)
                if (devKey.isEmpty()) continue
                val entry = devicesObj.optJSONObject(devKey) ?: continue
                val bandsArr = entry.optJSONArray("b")
                val deltas = List(10) { idx ->
                    val rawV = bandsArr?.optDouble(idx, 0.0) ?: 0.0
                    safeFloat(rawV, 0f).coerceIn(-TASTE_BAND_DELTA_MAX_DB, TASTE_BAND_DELTA_MAX_DB)
                }
                val widthDelta = safeFloat(entry.optDouble("w", 0.0), 0f)
                    .coerceIn(-TASTE_WIDTH_DELTA_MAX, TASTE_WIDTH_DELTA_MAX)
                val count = entry.optInt("n", 0).coerceIn(0, 999)
                val twArr = entry.optJSONArray("tw")
                val trainedWeights = if (twArr != null && twArr.length() >= 5) {
                    List(5) { idx ->
                        safeFloat(twArr.optDouble(idx, 1.0), 1.0f).coerceIn(0.85f, 1.25f)
                    }
                } else {
                    emptyList()
                }
                if (count > 0 || trainedWeights.size == 5) {
                    out[devKey] = DeviceTasteResidual(
                        bandDeltas = deltas,
                        spatialWidthDelta = widthDelta,
                        sampleCount = count.coerceAtLeast(if (trainedWeights.size == 5) 1 else 0),
                        trainedSepWeights = trainedWeights
                    )
                }
            }
            out
        }.getOrDefault(emptyMap())
    }

    @Synchronized
    fun saveTasteResiduals(residuals: Map<String, DeviceTasteResidual>) {
        val trimmed = residuals.entries
            .filter { it.key.isNotBlank() && (it.value.sampleCount > 0 || it.value.trainedSepWeights.size == 5) }
            .sortedByDescending { it.value.sampleCount.coerceAtLeast(if (it.value.trainedSepWeights.size == 5) 1 else 0) }
            .take(MAX_TASTE_DEVICES)
            .toMutableList()

        var json = serializeTasteResidualsCompact(trimmed)
        while (json.toByteArray(Charsets.UTF_8).size > MAX_TASTE_RESIDUAL_BYTES && trimmed.isNotEmpty()) {
            trimmed.removeAt(trimmed.lastIndex)
            json = serializeTasteResidualsCompact(trimmed)
        }
        if (json.toByteArray(Charsets.UTF_8).size <= MAX_TASTE_RESIDUAL_BYTES) {
            writeAtomically(tasteResidualsFile, json)
        }
    }

    @Synchronized
    fun tasteResidualsFileBytes(): Long {
        val f = tasteResidualsFile
        return if (f.exists()) f.length() else 0L
    }

    private fun serializeTasteResidualsCompact(
        entries: List<Map.Entry<String, DeviceTasteResidual>>
    ): String {
        val devicesObj = JSONObject()
        for ((rawKey, res) in entries) {
            val cleanKey = rawKey.trim().take(48)
            if (cleanKey.isEmpty()) continue
            val bArr = JSONArray()
            for (i in 0 until 10) {
                val clamped = res.bandDeltas.getOrElse(i) { 0f }
                    .let { if (it.isFinite()) it.coerceIn(-TASTE_BAND_DELTA_MAX_DB, TASTE_BAND_DELTA_MAX_DB) else 0f }
                val rounded = (clamped * 100f).roundToInt() / 100.0
                bArr.put(rounded)
            }
            val safeW = if (res.spatialWidthDelta.isFinite()) {
                (res.spatialWidthDelta.coerceIn(-TASTE_WIDTH_DELTA_MAX, TASTE_WIDTH_DELTA_MAX) * 100f).roundToInt() / 100.0
            } else {
                0.0
            }
            devicesObj.put(
                cleanKey,
                JSONObject().apply {
                    put("b", bArr)
                    put("w", safeW)
                    put("n", res.sampleCount.coerceIn(1, 999))
                    if (res.trainedSepWeights.size == 5) {
                        val twArr = JSONArray()
                        for (i in 0 until 5) {
                            val clamped = res.trainedSepWeights[i].let { if (it.isFinite()) it.coerceIn(0.85f, 1.25f) else 1.0f }
                            twArr.put((clamped * 100f).roundToInt() / 100.0)
                        }
                        put("tw", twArr)
                    }
                }
            )
        }
        return JSONObject().apply { put("d", devicesObj) }.toString()
    }

    private fun readByokFileOnlyOrNull(): ByokCloudAiConfig? {
        val file = byokCloudAiFile
        if (!file.exists() || !file.isFile || file.length() > MAX_BYOK_JSON_BYTES) {
            return null
        }
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        return runCatching {
            val o = JSONObject(raw)
            val provider = ByokCloudAiProvider.fromId(o.optString("provider", ByokCloudAiProvider.GEMINI.id))
            val key = o.optString("apiKey", "")
                .trim()
                .filter { !it.isISOControl() }
                .take(MAX_BYOK_KEY_CHARS)
            val model = o.optString("modelName", provider.defaultModel)
                .trim()
                .filter { !it.isISOControl() }
                .take(80)
                .ifBlank { provider.defaultModel }
            val rawEndpoint = o.optString("customEndpointUrl", "").trim()
            val safeEndpoint = if (provider == ByokCloudAiProvider.OPENAI_COMPATIBLE && rawEndpoint.isNotEmpty()) {
                YouTubeAudioSearchClient.validateSafeHttpsUrl(rawEndpoint).orEmpty()
            } else {
                ""
            }
            ByokCloudAiConfig(
                provider = provider,
                apiKey = key,
                modelName = model,
                customEndpointUrl = safeEndpoint
            )
        }.getOrNull()
    }

    private fun readLegacyByokFromSettingsFileOrNull(): ByokCloudAiConfig? {
        val raw = readTextSafely(settingsFile) ?: return null
        return runCatching {
            val o = JSONObject(raw)
            val legacyKey = o.optString("customAiApiKey", "")
                .trim()
                .filter { !it.isISOControl() }
                .take(MAX_BYOK_KEY_CHARS)
            if (legacyKey.isBlank()) return@runCatching null
            val legacyModel = o.optString("customAiModel", ByokCloudAiProvider.GEMINI.defaultModel)
                .trim()
                .filter { !it.isISOControl() }
                .take(80)
                .ifBlank { ByokCloudAiProvider.GEMINI.defaultModel }
            ByokCloudAiConfig(
                provider = ByokCloudAiProvider.GEMINI,
                apiKey = legacyKey,
                modelName = legacyModel
            )
        }.getOrNull()
    }

    private fun stripLegacyByokFieldsFromSettingsFileIfPresent() {
        val raw = readTextSafely(settingsFile) ?: return
        val hasLegacy = runCatching {
            val o = JSONObject(raw)
            o.has("customAiApiKey") || o.has("customAiModel")
        }.getOrDefault(false)
        if (hasLegacy) {
            runCatching { saveSettings(loadSettings()) }
        }
    }

    @Synchronized
    fun loadByokCloudAiConfig(): ByokCloudAiConfig {
        if (byokCloudAiFile.exists()) {
            return readByokFileOnlyOrNull() ?: ByokCloudAiConfig()
        }
        val migratedLegacy = readLegacyByokFromSettingsFileOrNull()
        if (migratedLegacy != null) {
            val saved = saveByokCloudAiConfig(migratedLegacy)
            stripLegacyByokFieldsFromSettingsFileIfPresent()
            return saved
        }
        return ByokCloudAiConfig()
    }

    /**
     * Persists optional BYOK Cloud AI configuration atomically to [byokCloudAiFile] ONLY (single source of truth).
     * Never duplicates the API key into [settingsFile], never logs the key, and rejects non-HTTPS/private/SSRF URLs.
     */
    @Synchronized
    fun saveByokCloudAiConfig(config: ByokCloudAiConfig): ByokCloudAiConfig {
        val cleanKey = sanitizeHttpHeaderApiKey(config.apiKey)
        val cleanModel = sanitizeModelName(config.modelName, config.provider)
        val cleanEndpoint = if (config.provider == ByokCloudAiProvider.OPENAI_COMPATIBLE && config.customEndpointUrl.isNotBlank()) {
            YouTubeAudioSearchClient.validateSafeHttpsUrl(config.customEndpointUrl).orEmpty()
        } else {
            ""
        }
        val sanitized = ByokCloudAiConfig(
            provider = config.provider,
            apiKey = cleanKey,
            modelName = cleanModel,
            customEndpointUrl = cleanEndpoint
        )
        val json = JSONObject().apply {
            put("version", 1)
            put("provider", sanitized.provider.id)
            put("apiKey", sanitized.apiKey)
            put("modelName", sanitized.modelName)
            put("customEndpointUrl", sanitized.customEndpointUrl)
        }.toString()
        if (json.toByteArray(Charsets.UTF_8).size <= MAX_BYOK_JSON_BYTES) {
            writeAtomically(byokCloudAiFile, json, ownerOnlyPermissions = true)
        }
        stripLegacyByokFieldsFromSettingsFileIfPresent()
        return sanitized
    }

    @Synchronized
    fun clearByokCloudAiConfig(): Boolean {
        runCatching {
            val tmp = safeChild("${byokCloudAiFile.name}.tmp")
            if (tmp.exists()) tmp.delete()
        }
        val deleted = runCatching {
            val f = byokCloudAiFile
            !f.exists() || f.delete()
        }.getOrDefault(false)
        stripLegacyByokFieldsFromSettingsFileIfPresent()
        return deleted
    }

    private fun readTextSafely(file: File): String? {
        if (!file.exists() || !file.isFile || file.length() > MAX_JSON_BYTES) return null
        return runCatching {
            file.inputStream().use { input ->
                val buf = ByteArray(4096)
                val out = java.io.ByteArrayOutputStream()
                var total = 0
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_JSON_BYTES) return null
                    out.write(buf, 0, read)
                }
                out.toString(Charsets.UTF_8.name())
            }
        }.getOrNull()
    }

    private fun applyOwnerOnlyPermissions(file: File) {
        runCatching {
            file.setReadable(false, false)
            file.setWritable(false, false)
            file.setExecutable(false, false)
            file.setReadable(true, true)
            file.setWritable(true, true)
        }
    }

    private fun writeAtomically(file: File, content: String, ownerOnlyPermissions: Boolean = false) {
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_JSON_BYTES) return
        val tmp = safeChild("${file.name}.tmp")
        runCatching {
            if (ownerOnlyPermissions) {
                if (tmp.exists()) tmp.delete()
                tmp.createNewFile()
                applyOwnerOnlyPermissions(tmp)
            }
            tmp.writeBytes(bytes)
            if (ownerOnlyPermissions) {
                applyOwnerOnlyPermissions(tmp)
            }
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
            if (ownerOnlyPermissions) {
                applyOwnerOnlyPermissions(file)
            }
        }
        runCatching {
            if (tmp.exists()) tmp.delete()
        }
    }

    companion object {
        const val MAX_JSON_BYTES = 512 * 1024 // 512 KB strict security cap
        const val MAX_BYOK_JSON_BYTES = 16 * 1024 // 16 KB strict cap for BYOK config
        const val MAX_BYOK_KEY_CHARS = 256
        const val MAX_TASTE_RESIDUAL_BYTES = 8 * 1024 // 8 KB strict cap for per-device learned taste JSON

        fun sanitizeHttpHeaderApiKey(rawKey: String): String =
            rawKey.trim()
                .filter { ch -> ch.code in 0x21..0x7E }
                .take(MAX_BYOK_KEY_CHARS)

        fun sanitizeModelName(rawModel: String, provider: ByokCloudAiProvider): String {
            val base = rawModel.trim()
                .filter { ch -> ch.code in 0x21..0x7E }
                .take(80)
            if (base.contains("..") || base.contains('?') || base.contains('#') || base.contains('\\')) {
                return provider.defaultModel
            }
            val safe = if (provider == ByokCloudAiProvider.GEMINI) {
                base.filter { ch -> ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '.' || ch == '_' || ch == '-' }
            } else {
                base.filter { ch -> ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '.' || ch == '_' || ch == '-' || ch == '/' || ch == ':' }
            }
            return if (safe.isBlank() || safe.startsWith("/") || safe.endsWith("/")) {
                provider.defaultModel
            } else {
                safe
            }
        }

        fun maskApiKey(rawKey: String): String {
            val trimmed = rawKey.trim()
            if (trimmed.isEmpty()) return ""
            if (trimmed.length <= 8) {
                return "••••${trimmed.takeLast(minOf(2, trimmed.length))}"
            }
            return "${trimmed.take(4)}••••${trimmed.takeLast(4)}"
        }
        const val MAX_TASTE_DEVICES = 24
        const val TASTE_BAND_DELTA_MAX_DB = 2.5f
        const val TASTE_WIDTH_DELTA_MAX = 0.25f
        const val TASTE_EMA_ALPHA = 0.20f
        const val TASTE_BLEND_WEIGHT = 0.30f
        const val MAX_USER_PRESETS = 100
        const val MAX_SONG_CACHE_ENTRIES = 200
        const val MAX_PREFERRED_DEVICE_PROFILES = 64
        const val MAX_PER_APP_RULES = 48

        fun updateResidualEma(
            existing: DeviceTasteResidual?,
            bandDiffs: List<Float>? = null,
            spatialWidthDiff: Float? = null,
            alpha: Float = TASTE_EMA_ALPHA
        ): DeviceTasteResidual {
            val safeAlpha = alpha.coerceIn(0.05f, 0.50f)
            val prevBands = existing?.bandDeltas?.takeIf { it.size == 10 } ?: List(10) { 0f }
            val nextBands = if (bandDiffs != null && bandDiffs.size == 10) {
                List(10) { i ->
                    val prev = prevBands[i]
                    val diff = bandDiffs[i].let { if (it.isFinite()) it.coerceIn(-4.5f, 4.5f) else 0f }
                    val updated = (prev * (1f - safeAlpha) + diff * safeAlpha)
                        .coerceIn(-TASTE_BAND_DELTA_MAX_DB, TASTE_BAND_DELTA_MAX_DB)
                    (updated * 100f).roundToInt() / 100f
                }
            } else {
                prevBands
            }
            val prevWidth = existing?.spatialWidthDelta ?: 0f
            val nextWidth = if (spatialWidthDiff != null && spatialWidthDiff.isFinite()) {
                val clampedDiff = spatialWidthDiff.coerceIn(-0.60f, 0.60f)
                val updated = (prevWidth * (1f - safeAlpha) + clampedDiff * safeAlpha)
                    .coerceIn(-TASTE_WIDTH_DELTA_MAX, TASTE_WIDTH_DELTA_MAX)
                (updated * 100f).roundToInt() / 100f
            } else {
                prevWidth
            }
            return DeviceTasteResidual(
                bandDeltas = nextBands,
                spatialWidthDelta = nextWidth,
                sampleCount = ((existing?.sampleCount ?: 0) + 1).coerceAtMost(999),
                trainedSepWeights = existing?.trainedSepWeights ?: emptyList()
            )
        }

        private val PREAMP_REGEX = Regex("""(?i)^\s*Preamp\s*:\s*([-+]?\d+(?:[.,]\d+)?)\s*(?:dB)?""")
        private val FILTER_REGEX = Regex(
            """(?i)^\s*Filter(?:\s+\d+)?\s*:?\s*(ON|OFF)\s+([A-Z]+)\s+Fc\s+([-+]?\d+(?:[.,]\d+)?)\s*(?:Hz)?\s+Gain\s+([-+]?\d+(?:[.,]\d+)?)\s*(?:dB)?(?:\s+Q\s+([-+]?\d+(?:[.,]\d+)?))?"""
        )
        private val GRAPHIC_EQ_PAIR_REGEX = Regex("""([-+]?\d+(?:[.,]\d+)?)\s+([-+]?\d+(?:[.,]\d+)?)""")

        /**
         * Parses standard Equalizer APO / AutoEQ `.txt` files (`Preamp:`, `Filter ON PK/LS/HS Fc ... Gain ... Q ...`,
         * and `GraphicEQ:`) into a clamped, Studio-EQ-safe [StudioPreset].
         */
        fun parseEqualizerApoTxt(rawText: String, presetTitleHint: String? = null): StudioPreset? {
            if (rawText.isBlank() || rawText.length > MAX_JSON_BYTES) return null
            var preampDb = 0.0f
            val parsedPeq = mutableListOf<PeqBand>()
            var parsedGraphicPairs: List<Pair<Float, Float>>? = null
            var commentTitle: String? = null

            rawText.lineSequence().take(512).forEach { rawLine ->
                val line = rawLine.trim()
                if (line.isEmpty()) return@forEach
                if (line.startsWith("#")) {
                    val clean = line.removePrefix("#").trim()
                    if (commentTitle == null && clean.startsWith("Studio EQ Preset:", ignoreCase = true)) {
                        commentTitle = clean.substringAfter(":").trim().take(36).ifBlank { null }
                    }
                    return@forEach
                }

                PREAMP_REGEX.find(line)?.let { m ->
                    val rawP = m.groupValues[1].replace(',', '.').toFloatOrNull()
                    if (rawP != null && rawP.isFinite()) {
                        preampDb = ((rawP.coerceIn(-2.0f, 0.0f) * 10f).roundToInt() / 10f)
                    }
                    return@forEach
                }

                FILTER_REGEX.find(line)?.let { m ->
                    val enabled = m.groupValues[1].equals("ON", ignoreCase = true)
                    if (!enabled) return@forEach
                    val typeCode = m.groupValues[2].uppercase(Locale.US)
                    val filterType = when (typeCode) {
                        "LS", "LSC", "LP" -> PeqFilterType.LOW_SHELF
                        "HS", "HSC", "HP" -> PeqFilterType.HIGH_SHELF
                        else -> PeqFilterType.PEAK
                    }
                    val fc = m.groupValues[3].replace(',', '.').toFloatOrNull()?.roundToInt()?.coerceIn(20, 20000)
                        ?: return@forEach
                    val gain = m.groupValues[4].replace(',', '.').toFloatOrNull()?.let {
                        if (it.isFinite()) (it.coerceIn(-12.0f, 12.0f) * 10f).roundToInt() / 10f else 0f
                    } ?: return@forEach
                    val qVal = m.groupValues.getOrNull(5)?.replace(',', '.')?.toFloatOrNull()?.let {
                        if (it.isFinite()) it.coerceIn(0.30f, 8.0f) else 1.41f
                    } ?: 1.41f
                    parsedPeq.add(
                        PeqBand(
                            centerHz = fc,
                            gainDb = gain,
                            q = qVal,
                            filterType = filterType,
                            enabled = true
                        )
                    )
                    return@forEach
                }

                if (line.startsWith("GraphicEQ:", ignoreCase = true)) {
                    val body = line.substringAfter(":")
                    val pairs = body.split(";").mapNotNull { seg ->
                        val match = GRAPHIC_EQ_PAIR_REGEX.find(seg.trim()) ?: return@mapNotNull null
                        val freq = match.groupValues[1].replace(',', '.').toFloatOrNull() ?: return@mapNotNull null
                        val gain = match.groupValues[2].replace(',', '.').toFloatOrNull() ?: return@mapNotNull null
                        if (freq.isFinite() && gain.isFinite()) {
                            freq.coerceIn(20f, 20000f) to gain.coerceIn(-12f, 12f)
                        } else null
                    }
                    if (pairs.isNotEmpty()) {
                        parsedGraphicPairs = pairs.sortedBy { it.first }
                    }
                }
            }

            if (parsedPeq.isEmpty() && parsedGraphicPairs == null) return null

            val finalBands10: List<Float>
            val finalBands15: List<Float>
            val finalPeq: List<PeqBand>
            val targetMode: EqMode

            if (parsedPeq.isNotEmpty()) {
                val sortedPeq = parsedPeq.sortedBy { it.centerHz }
                val normalizedPeq = if (sortedPeq.size >= 10) {
                    sortedPeq.take(15)
                } else {
                    // Pad cleanly up to 10 editable PEQ slots without altering active response
                    val mutable = sortedPeq.toMutableList()
                    var idx = 0
                    while (mutable.size < 10 && idx < BAND_FREQUENCIES.size) {
                        val candidateHz = BAND_FREQUENCIES[idx++]
                        if (mutable.none { abs(ln(it.centerHz.toDouble()) - ln(candidateHz.toDouble())) < 0.25 }) {
                            mutable.add(PeqBand(centerHz = candidateHz, gainDb = 0f, q = 1.41f, filterType = PeqFilterType.PEAK))
                        }
                    }
                    mutable.sortedBy { it.centerHz }.take(10)
                }
                finalPeq = normalizedPeq
                finalBands10 = EqBandHelper.peqToBands10(sortedPeq)
                finalBands15 = EqBandHelper.peqToBands15(sortedPeq)
                targetMode = EqMode.PARAMETRIC
            } else {
                val pairs = parsedGraphicPairs!!
                val srcFreqs = IntArray(pairs.size) { pairs[it].first.roundToInt() }
                val srcGains = pairs.map { it.second }
                finalBands10 = EqBandHelper.resampleLogCurve(srcFreqs, srcGains, BAND_FREQUENCIES)
                finalBands15 = EqBandHelper.resampleLogCurve(srcFreqs, srcGains, BAND_FREQUENCIES_15)
                finalPeq = EqBandHelper.defaultPeqBandsFrom(finalBands10)
                targetMode = EqMode.FIFTEEN_BAND
            }

            val title = (presetTitleHint?.trim()?.takeIf { it.isNotBlank() } ?: commentTitle ?: "APO Imported")
                .removeSuffix(".txt")
                .removeSuffix(".TXT")
                .trim()
                .take(36)
                .ifBlank { "APO Imported" }

            return StudioPreset(
                id = "user_apo_${System.currentTimeMillis()}",
                title = title,
                subtitle = "APO/AutoEQ (${if (parsedPeq.isNotEmpty()) "${parsedPeq.size} filters" else "GraphicEQ"}) • Preamp ${String.format(Locale.US, "%.1f dB", preampDb)}",
                category = "User",
                bands = finalBands10,
                preampDb = preampDb,
                speakerProtection = false,
                isUserPreset = true,
                eqMode = targetMode,
                bands15 = finalBands15,
                peqBands = finalPeq
            )
        }

        /**
         * Serializes a [StudioPreset] (or current [DeviceProfile]) to standard Equalizer APO `.txt` format.
         */
        fun exportPresetToEqualizerApoTxt(
            preset: StudioPreset,
            activeProfile: DeviceProfile? = null
        ): String {
            val sb = StringBuilder()
            val mode = preset.eqMode ?: activeProfile?.eqMode ?: EqMode.TEN_BAND
            val safePreamp = ((preset.preampDb.coerceIn(-2.0f, 0.0f) * 10f).roundToInt() / 10f)
            sb.appendLine("# Studio EQ Preset: ${preset.title}")
            sb.appendLine("# Mode: ${mode.label}")
            sb.appendLine(String.format(Locale.US, "Preamp: %.1f dB", safePreamp))

            when (mode) {
                EqMode.PARAMETRIC -> {
                    val filters = (preset.peqBands ?: activeProfile?.peqBands ?: EqBandHelper.defaultPeqBandsFrom(preset.bands))
                        .sortedBy { it.centerHz }
                    filters.forEachIndexed { idx, band ->
                        val stateToken = if (band.enabled) "ON" else "OFF"
                        val gain = (band.gainDb.coerceIn(-12.0f, 12.0f) * 10f).roundToInt() / 10f
                        val q = band.q.coerceIn(0.30f, 8.0f)
                        sb.appendLine(
                            String.format(
                                Locale.US,
                                "Filter %d: %s %s Fc %d Hz Gain %.1f dB Q %.2f",
                                idx + 1,
                                stateToken,
                                band.filterType.apoCode,
                                band.centerHz.coerceIn(20, 20000),
                                gain,
                                q
                            )
                        )
                    }
                }
                EqMode.FIFTEEN_BAND -> {
                    val bands15 = preset.bands15 ?: EqBandHelper.resample10To15(preset.bands)
                    for (i in BAND_FREQUENCIES_15.indices) {
                        val gain = ((bands15.getOrElse(i) { 0f }.coerceIn(-12.0f, 12.0f)) * 10f).roundToInt() / 10f
                        sb.appendLine(
                            String.format(
                                Locale.US,
                                "Filter %d: ON PK Fc %d Hz Gain %.1f dB Q 1.41",
                                i + 1,
                                BAND_FREQUENCIES_15[i],
                                gain
                            )
                        )
                    }
                }
                EqMode.TEN_BAND -> {
                    for (i in BAND_FREQUENCIES.indices) {
                        val gain = ((preset.bands.getOrElse(i) { 0f }.coerceIn(-12.0f, 12.0f)) * 10f).roundToInt() / 10f
                        sb.appendLine(
                            String.format(
                                Locale.US,
                                "Filter %d: ON PK Fc %d Hz Gain %.1f dB Q 1.41",
                                i + 1,
                                BAND_FREQUENCIES[i],
                                gain
                            )
                        )
                    }
                }
            }
            return sb.toString()
        }
    }
}
