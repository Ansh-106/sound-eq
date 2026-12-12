package com.example.dsp

import android.bluetooth.BluetoothClass
import android.media.AudioDeviceInfo
import android.os.Build
import com.example.model.AudioTarget
import com.example.model.ConnectedOutputKind
import com.example.model.DetectedOutputDevice
import com.example.model.DeviceCategory100M
import com.example.model.DevicePresetMatch100M
import com.example.model.DeviceProfile
import com.example.model.MediaTrackInfo
import com.example.model.MidShiftSensitivity
import com.example.model.StudioPreset

/**
 * Lightweight, zero-heap Device & Media AI Agent (`DeviceMediaAgent`):
 *
 * Classifies the true active media output hardware (with saved manual override first,
 * strict speaker-first priority, tightened car audio rules, and generic `"Bluetooth Audio"`
 * stop-word stripping) and blends the matched [DeviceAcousticManifold100M] / [PhoneSpeakerManifold5M]
 * calibration with live media content via [SongIqEngine].
 */
class DeviceMediaAgent(
    private val deviceManifold100M: DeviceAcousticManifold100M,
    private val phoneManifold: PhoneSpeakerManifold5M,
    private val songIqEngine: SongIqEngine,
    private val absoluteManifold1B: AbsoluteSoundManifold1B? = null
) {

    data class DeviceClassification(
        val category: DeviceCategory100M,
        val outputKind: ConnectedOutputKind,
        val uiTypeLabel: String,
        val isManualOverride: Boolean,
        val reason: String
    )

    data class AgentDecision(
        val classification: DeviceClassification,
        val match100M: DevicePresetMatch100M,
        val badgeText: String,
        val baseProfile: DeviceProfile,
        val adaptationResult: SongIqEngine.AdaptationResult?,
        val shouldAutoApplyProfile: Boolean = true
    )

    fun resolveForDeviceAndContent(
        detected: DetectedOutputDevice,
        manualOverrides: Map<String, DeviceCategory100M>,
        savedPreferredProfile: DeviceProfile?,
        seedMemoryProfile: DeviceProfile?,
        track: MediaTrackInfo,
        fft7: FloatArray,
        sensitivity: MidShiftSensitivity,
        aiAccessEnabled: Boolean,
        aiAutoEqEnabled: Boolean,
        smartAutoActive: Boolean,
        aiPresetsEnabled: Boolean,
        aiMasterDspEnabled: Boolean,
        aiIndustryRackEnabled: Boolean,
        aiMsImagerEnabled: Boolean,
        aiSubExciterEnabled: Boolean,
        aiMultibandGlueEnabled: Boolean,
        aiTruePeakLimiterEnabled: Boolean,
        aiLrBalanceEnabled: Boolean,
        aiBetaDspEnabled: Boolean,
        aiSpatial3dEnabled: Boolean,
        allowFlowAi: Boolean,
        userOverrodeMaster: Boolean,
        userOverrodeBeta: Boolean,
        userOverrodeSpatial: Boolean,
        userOverrodeStereo: Boolean,
        userOverrodePresets: Boolean,
        userOverrodeIndustryRack: Boolean,
        userOverrodeMsImager: Boolean,
        userOverrodeSubExciter: Boolean,
        userOverrodeMultibandGlue: Boolean,
        userOverrodeTruePeakLimiter: Boolean,
        userOverrodeLrBalance: Boolean,
        userOverrodeFlowMap: Boolean,
        lockedFlowNodes: Set<String>,
        userPresets: List<StudioPreset>,
        hiddenBuiltInPresetIds: Set<String>,
        userPinnedBassBoost: Boolean,
        userPinnedVocalClarity: Boolean,
        userPinnedTrebleAir: Boolean,
        userPinnedSpeakerProtection: Boolean,
        dolbySynergyActive: Boolean,
        aiPeqEnabled: Boolean = true,
        lockedPeqBands: Set<Int> = emptySet(),
        activeTarget: AudioTarget = AudioTarget.AUTO,
        forceApply: Boolean = false,
        learnedTasteResidual: com.example.data.StudioStorageRepository.DeviceTasteResidual? = null,
        phoneHardwareHint: String? = null
    ): AgentDecision {
        val classification = classifyDevice(detected, manualOverrides)
        val resolvedPhoneHint = when {
            classification.outputKind != ConnectedOutputKind.PHONE_SPEAKER -> ""
            phoneHardwareHint != null -> phoneHardwareHint
            else -> "${Build.MANUFACTURER.orEmpty()} ${Build.MODEL.orEmpty()}".trim()
        }
        val match100M = deviceManifold100M.matchOnConnect(
            productName = detected.deviceName,
            rawDeviceType = detected.rawType,
            outputKind = classification.outputKind,
            preferredCategory = classification.category,
            phoneHardwareHint = resolvedPhoneHint
        )
        val overridePrefix = if (classification.isManualOverride) "Manual Type • " else ""
        val badgeText = "$overridePrefix${match100M.deviceName} • ${classification.uiTypeLabel} ${match100M.formattedPresetId}"
        val shouldAutoApplyProfile = forceApply || activeTarget == AudioTarget.AUTO

        val effectiveTarget = if (classification.outputKind == ConnectedOutputKind.PHONE_SPEAKER) {
            AudioTarget.PHONE_SPEAKER
        } else {
            detected.target
        }

        val effectiveSavedPreferred = savedPreferredProfile?.takeUnless { saved ->
            !classification.isManualOverride &&
                isStaleSpeakerMappedToCar(detected.deviceName, saved, manualOverrides)
        }
        val effectiveSeedMemory = seedMemoryProfile?.takeUnless { seed ->
            !classification.isManualOverride &&
                classification.category == DeviceCategory100M.PARTY_SPEAKER &&
                isStaleCarAudioProfile(seed)
        }

        if (!shouldAutoApplyProfile) {
            val preservedBase = effectiveSeedMemory
                ?: effectiveSavedPreferred
                ?: DeviceProfile.defaultForKind(classification.outputKind, detected.deviceName)
            return AgentDecision(
                classification = classification,
                match100M = match100M,
                badgeText = badgeText,
                baseProfile = preservedBase,
                adaptationResult = null,
                shouldAutoApplyProfile = false
            )
        }

        val manifoldBase = if (effectiveSavedPreferred != null && !classification.isManualOverride) {
            effectiveSavedPreferred
        } else {
            val seedBase = effectiveSeedMemory ?: DeviceProfile.defaultForKind(classification.outputKind, detected.deviceName)
            var matchedProfile = deviceManifold100M.toDeviceProfile(match100M, seedBase)
            val calSpec = DeviceCalibrationEngine.getCalibrationSpec(
                category = classification.category,
                outputKind = classification.outputKind,
                effectiveTarget = effectiveTarget,
                dolbySynergyActive = dolbySynergyActive
            )
            matchedProfile = DeviceCalibrationEngine.applyCalibrationToProfile(
                profile = matchedProfile,
                spec = calSpec,
                lockedPeqBands = lockedPeqBands,
                userPinnedBassBoost = userPinnedBassBoost,
                userPinnedVocalClarity = userPinnedVocalClarity,
                userPinnedTrebleAir = userPinnedTrebleAir,
                userPinnedSpeakerProtection = userPinnedSpeakerProtection,
                dolbySynergyActive = dolbySynergyActive
            )
            if (effectiveTarget == AudioTarget.PHONE_SPEAKER || classification.category == DeviceCategory100M.PHONE_SPEAKER) {
                val phoneCal = phoneManifold.lookupCalibration(
                    fft7 = fft7,
                    trackFlavor = songIqEngine.classifyTrackFlavor(track.displayTitle),
                    soundSeparationEnabled = matchedProfile.soundSeparationEnabled
                )
                matchedProfile = matchedProfile.copy(
                    phoneManifold5MPresetId = phoneCal.manifoldPresetId,
                    subMonoCutoffHz = phoneCal.subMonoCutoffHz,
                    spatialDeHarshAmount = phoneCal.deHarshAmount,
                    microHaasDelayMs = phoneCal.microHaasDelayMs,
                    speakerProtection = true,
                    spatialMode = PhoneSpeakerManifold5M.resolvePhoneSpatialMode(
                        currentMode = matchedProfile.spatialMode,
                        aiAccessEnabled = aiAccessEnabled,
                        userOverrodeSpatial = userOverrodeSpatial
                    )
                )
            }
            matchedProfile
        }

        val shouldSynthesize = (effectiveSavedPreferred == null || classification.isManualOverride) &&
            aiAccessEnabled &&
            (aiAutoEqEnabled || smartAutoActive)

        var enrichedBase = manifoldBase
        if (shouldSynthesize && aiPeqEnabled && effectiveSavedPreferred == null && absoluteManifold1B != null) {
            val appCat = AbsoluteSoundManifold1B.classifyAppCategory(track.packageName, track.displayTitle)
            val vec1B = absoluteManifold1B.queryUnified(
                fft7 = fft7,
                deviceCategory = classification.category,
                appCategory = appCat,
                dolbySynergyActive = dolbySynergyActive,
                userPinnedBassBoost = userPinnedBassBoost,
                userPinnedVocalClarity = userPinnedVocalClarity,
                userPinnedTrebleAir = userPinnedTrebleAir,
                userPinnedSpeakerProtection = userPinnedSpeakerProtection,
                currentBands10 = manifoldBase.bands,
                currentPreampDb = manifoldBase.preampDb
            )
            enrichedBase = manifoldBase.copy(
                peqBands = com.example.model.EqBandHelper.mergeAiPeqWithLocks(
                    currentPeq = manifoldBase.peqBands,
                    aiPeq = vec1B.peqBands,
                    lockedIndices = lockedPeqBands,
                    dolbySynergyActive = dolbySynergyActive
                ),
                bands15 = com.example.model.EqBandHelper.resample10To15(manifoldBase.bands)
            )
        }

        val tasteBlendedBase = if (aiAccessEnabled &&
            !shouldSynthesize &&
            effectiveSavedPreferred == null &&
            learnedTasteResidual != null &&
            learnedTasteResidual.hasLearnedTaste
        ) {
            val w = com.example.data.StudioStorageRepository.TASTE_BLEND_WEIGHT
            val maxD = com.example.data.StudioStorageRepository.TASTE_BAND_DELTA_MAX_DB
            val maxW = com.example.data.StudioStorageRepository.TASTE_WIDTH_DELTA_MAX
            val cap = if (dolbySynergyActive) 3.5f else 10.0f
            val nextBands = List(10) { i ->
                val baseVal = enrichedBase.bands.getOrElse(i) { 0f }
                val delta = learnedTasteResidual.bandDeltas.getOrElse(i) { 0f }.coerceIn(-maxD, maxD)
                (((baseVal + delta * w).coerceIn(-cap, cap)) * 10f).toInt() / 10f
            }
            val rawNextWidth = enrichedBase.spatialWidth + learnedTasteResidual.spatialWidthDelta.coerceIn(-maxW, maxW) * w
            val nextWidth = if (dolbySynergyActive) {
                HardwareDspController.remapDolbyWidth(rawNextWidth)
            } else {
                rawNextWidth.coerceIn(0.5f, 2.0f)
            }
            enrichedBase.copy(
                bands = nextBands,
                bands15 = com.example.model.EqBandHelper.resample10To15(nextBands),
                spatialWidth = nextWidth
            )
        } else {
            enrichedBase
        }

        val pinnedBase = tasteBlendedBase.copy(
            bassBoost = if (userPinnedBassBoost) true else tasteBlendedBase.bassBoost,
            vocalClarity = if (userPinnedVocalClarity) true else tasteBlendedBase.vocalClarity,
            trebleAir = if (userPinnedTrebleAir) true else tasteBlendedBase.trebleAir,
            speakerProtection = if (userPinnedSpeakerProtection) true else tasteBlendedBase.speakerProtection,
            preampDb = tasteBlendedBase.preampDb.coerceIn(-2.0f, 0.0f)
        )

        val adaptation = if (shouldSynthesize) {
            val res = songIqEngine.synthesizeForTrack(
                track = track,
                effectiveTarget = effectiveTarget,
                currentProfile = pinnedBase,
                fft7 = fft7,
                sensitivity = sensitivity,
                userOverrodeMaster = userOverrodeMaster,
                userOverrodeBeta = userOverrodeBeta,
                userOverrodeSpatial = userOverrodeSpatial,
                userOverrodeStereo = userOverrodeStereo,
                userOverrodePresets = userOverrodePresets,
                userOverrodeIndustryRack = userOverrodeIndustryRack,
                userOverrodeMsImager = userOverrodeMsImager,
                userOverrodeSubExciter = userOverrodeSubExciter,
                userOverrodeMultibandGlue = userOverrodeMultibandGlue,
                userOverrodeTruePeakLimiter = userOverrodeTruePeakLimiter,
                userOverrodeLrBalance = userOverrodeLrBalance,
                userOverrodeFlowMap = userOverrodeFlowMap,
                lockedFlowNodes = lockedFlowNodes,
                aiAllowsPresets = aiPresetsEnabled,
                aiAllowsMaster = aiMasterDspEnabled,
                aiAllowsIndustryRack = aiIndustryRackEnabled,
                aiAllowsMsImager = aiMsImagerEnabled,
                aiAllowsSubExciter = aiSubExciterEnabled,
                aiAllowsMultibandGlue = aiMultibandGlueEnabled,
                aiAllowsTruePeakLimiter = aiTruePeakLimiterEnabled,
                aiAllowsLrBalance = aiLrBalanceEnabled,
                aiAllowsBeta = aiBetaDspEnabled,
                aiAllowsSpatial = aiSpatial3dEnabled,
                aiAllowsFlowMap = allowFlowAi,
                aiAllowsPeq = aiPeqEnabled,
                lockedPeqBands = lockedPeqBands,
                userPresets = userPresets,
                hiddenBuiltInPresetIds = hiddenBuiltInPresetIds,
                userPinnedBassBoost = userPinnedBassBoost,
                userPinnedVocalClarity = userPinnedVocalClarity,
                userPinnedTrebleAir = userPinnedTrebleAir,
                userPinnedSpeakerProtection = userPinnedSpeakerProtection,
                dolbySynergyActive = dolbySynergyActive,
                outputKind = classification.outputKind,
                deviceCategory100M = classification.category,
                learnedTasteResidual = learnedTasteResidual
            )
            // Keep device spatial character (e.g. Speaker XTC Wide on BT speakers, or explicit manual override)
            val anchoredResult = if (!userOverrodeSpatial &&
                (classification.isManualOverride ||
                    classification.category == DeviceCategory100M.PARTY_SPEAKER ||
                    classification.category == DeviceCategory100M.CAR_AUDIO ||
                    classification.category == DeviceCategory100M.BUS_PA_SYSTEM ||
                    classification.category == DeviceCategory100M.HOME_THEATER)
            ) {
                res.copy(
                    spatialMode = match100M.spatialMode,
                    limiterCeilingDb = minOf(res.limiterCeilingDb, match100M.limiterCeilingDb).coerceIn(-2.0f, -0.3f)
                )
            } else {
                res
            }
            val activePresetLabel = anchoredResult.matchedPresetTitle ?: match100M.deviceName
            anchoredResult.copy(
                profileLabel = "100M: ${match100M.deviceName} • $activePresetLabel",
                statusMessage = "$badgeText • ${anchoredResult.spatialMode.label} • ${anchoredResult.masterDsp.label}"
            )
        } else {
            null
        }

        return AgentDecision(
            classification = classification,
            match100M = match100M,
            badgeText = badgeText,
            baseProfile = pinnedBase,
            adaptationResult = adaptation,
            shouldAutoApplyProfile = true
        )
    }

    companion object {
        private val WHITESPACE_REGEX = Regex("\\s+")

        private val GENERIC_STOP_WORDS = setOf(
            "bluetooth", "bt", "audio", "device", "media", "wireless", "stereo", "sound", "output", "route"
        )

        private val SPEAKER_FIRST_SUBSTRINGS = arrayOf(
            "boult bassbox", "bassbox", "partybox", "boombox", "soundbar",
            "bt speaker", "boat stone", "jbl flip", "jbl charge", "jbl xtreme",
            "jbl go", "jbl clip", "sony srs", "sony ult", "mivi roam",
            "zeb-", "zebronics", "tribit", "marshall", "portronics", "speaker"
        )

        private val SPEAKER_WORD_BOUNDARY_REGEX = Regex("(?:^|[^a-z0-9])speaker(?:s)?(?:[^a-z0-9]|$)")

        private val BUS_PA_BOUNDARY_REGEX = Regex(
            "(?:^|[^a-z0-9])(bus|coach|tourist coach|sleeper bus|ahuja|public address|pa system|pa horn|line array)(?:[^a-z0-9]|$)"
        )

        private val CAR_AUDIO_BOUNDARY_REGEX = Regex(
            "(?:^|[^a-z0-9])(car|car audio|car bt|car multimedia|my car|vehicle|head unit|pioneer|kenwood|alpine|jvc|sony xav|blaupunkt|maruti|suzuki|hyundai|tata|mahindra|toyota|honda|kia|ford|bmw|audi|mercedes|smartplay|carplay|android auto)(?:[^a-z0-9]|$)"
        )

        private val HOME_THEATER_BOUNDARY_REGEX = Regex(
            "(?:^|[^a-z0-9])(home theater|home theatre|denon|yamaha|onkyo|sonos|krk|genelec|studio monitor)(?:[^a-z0-9]|$)"
        )

        private val OVER_EAR_BOUNDARY_REGEX = Regex(
            "(?:^|[^a-z0-9])(wh-1000[a-z0-9]*|wh1000[a-z0-9]*|airpods max|qc35|qc45|bose qc|sennheiser|hd600|hd650|m50x|beyerdynamic|dt ?770|dt ?880|dt ?990|akg|hyperx|arctis|blackshark|iem|in-ear|headphone|headphones)(?:[^a-z0-9]|$)|ath-"
        )

        private val STALE_CAR_PROFILE_REGEX = Regex(
            "(?:^|[^a-z0-9])(car audio|car stereo|factory car|car cabin|car multimedia|car_audio|automotive|head unit|car bt)(?:[^a-z0-9]|$)"
        )

        fun normalizeDeviceKey(productName: String): String =
            productName.trim().lowercase().replace(WHITESPACE_REGEX, " ")

        fun extractProductNameFromPreferredKey(key: String): String {
            val raw = key.substringAfter("::", key)
            return normalizeDeviceKey(raw)
        }

        fun isStaleCarAudioProfile(profile: DeviceProfile): Boolean {
            val normName = normalizeDeviceKey(profile.profileName)
            val normStereo = normalizeDeviceKey(profile.stereoLayoutName)
            return STALE_CAR_PROFILE_REGEX.containsMatchIn(normName) ||
                STALE_CAR_PROFILE_REGEX.containsMatchIn(normStereo)
        }

        fun isStaleSpeakerMappedToCar(
            keyOrProductName: String,
            profile: DeviceProfile,
            manualOverrides: Map<String, DeviceCategory100M> = emptyMap()
        ): Boolean {
            val keyPrefix = if (keyOrProductName.contains("::")) {
                keyOrProductName.substringBefore("::").trim().lowercase()
            } else {
                ""
            }
            val productName = extractProductNameFromPreferredKey(keyOrProductName)
            val profileNorm = normalizeDeviceKey(profile.profileName)
            val matchesSpeaker = hasSpeakerPriorityToken(productName) || hasSpeakerPriorityToken(profileNorm)
            if (!matchesSpeaker) return false
            if (manualOverrides[productName] == DeviceCategory100M.CAR_AUDIO) return false
            val keyLooksLikeCar = keyPrefix == "car" || keyPrefix == "car_audio" || keyPrefix.contains("car")
            return keyLooksLikeCar || isStaleCarAudioProfile(profile)
        }

        fun reclassifyStaleSpeakerProfile(
            profile: DeviceProfile,
            productName: String = ""
        ): DeviceProfile {
            val cleanDisplay = productName.trim()
                .split(' ')
                .filter { it.isNotBlank() }
                .joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
            val speakerDefault = DeviceProfile.defaultForKind(
                ConnectedOutputKind.BLUETOOTH_SPEAKER,
                cleanDisplay.ifBlank { "Bluetooth Speaker" }
            )
            val nextName = if (cleanDisplay.isNotBlank()) {
                "100M: $cleanDisplay • Bluetooth Speaker"
            } else {
                "Bluetooth Speaker Reference"
            }
            return speakerDefault.copy(
                profileName = nextName,
                eqMode = profile.eqMode,
                spatialMode = com.example.model.SpatialRenderMode.CROSSTALK_CANCEL,
                limiterCeilingDb = minOf(speakerDefault.limiterCeilingDb, -0.5f).coerceIn(-2.0f, -0.3f),
                preampDb = speakerDefault.preampDb.coerceIn(-2.0f, 0.0f),
                bassBoost = profile.bassBoost,
                vocalClarity = profile.vocalClarity,
                trebleAir = profile.trebleAir,
                speakerProtection = profile.speakerProtection
            )
        }

        /**
         * Validates saved `preferredDeviceProfiles` on load: any entry whose product name matches
         * a known speaker token (e.g. `boult bassbox`, `partybox`, `jbl flip`, `boat stone`) that
         * was previously cached under `CAR_AUDIO` (and not manually locked to `CAR_AUDIO` via
         * `Change Type`) is purged/re-classified so stale pre-fix cache data never overrides
         * `PARTY_SPEAKER` (`Speaker XTC Wide`).
         */
        fun sanitizePreferredDeviceProfiles(
            profiles: MutableMap<String, DeviceProfile>,
            manualOverrides: Map<String, DeviceCategory100M> = emptyMap()
        ): Boolean {
            var changed = false
            val staleKeys = profiles.entries
                .filter { (k, v) -> isStaleSpeakerMappedToCar(k, v, manualOverrides) }
                .map { it.key }
            for (k in staleKeys) {
                val oldProfile = profiles.remove(k) ?: continue
                val productName = extractProductNameFromPreferredKey(k)
                val canonicalKey = "${ConnectedOutputKind.BLUETOOTH_SPEAKER.id}::${productName.take(48)}"
                profiles[canonicalKey] = reclassifyStaleSpeakerProfile(oldProfile, productName)
                changed = true
            }
            return changed
        }

        /**
         * Validates saved `deviceMemory` on load: any entry carrying a speaker token + stale
         * `CAR_AUDIO` mapping (without an explicit manual `CAR_AUDIO` override) is automatically
         * re-classified to `PARTY_SPEAKER` (`Speaker XTC Wide`).
         */
        fun sanitizeDeviceMemory(
            memory: MutableMap<AudioTarget, DeviceProfile>,
            manualOverrides: Map<String, DeviceCategory100M> = emptyMap()
        ): Boolean {
            var changed = false
            for ((target, profile) in memory.toMap()) {
                val normProfileName = normalizeDeviceKey(profile.profileName)
                if (hasSpeakerPriorityToken(normProfileName) && isStaleCarAudioProfile(profile)) {
                    val hasExplicitCarOverride = manualOverrides.any { (devKey, cat) ->
                        cat == DeviceCategory100M.CAR_AUDIO &&
                            devKey.isNotBlank() &&
                            normProfileName.contains(devKey)
                    }
                    if (!hasExplicitCarOverride) {
                        memory[target] = reclassifyStaleSpeakerProfile(profile)
                        changed = true
                    }
                }
            }
            return changed
        }

        fun stripGenericAudioStopWords(normalizedName: String): String {
            if (normalizedName.isBlank()) return ""
            val out = StringBuilder(normalizedName.length)
            var start = 0
            val len = normalizedName.length
            while (start < len) {
                while (start < len && !normalizedName[start].isLetterOrDigit()) start++
                if (start >= len) break
                var end = start
                while (end < len && (normalizedName[end].isLetterOrDigit() || normalizedName[end] == '-' || normalizedName[end] == '+')) {
                    end++
                }
                val token = normalizedName.substring(start, end)
                if (token !in GENERIC_STOP_WORDS) {
                    if (out.isNotEmpty()) out.append(' ')
                    out.append(token)
                }
                start = end
            }
            return out.toString()
        }

        fun hasSpeakerPriorityToken(normalizedName: String): Boolean {
            if (normalizedName.isBlank() || normalizedName == "phone internal speaker") return false
            for (tok in SPEAKER_FIRST_SUBSTRINGS) {
                if (tok == "zeb-") {
                    if (normalizedName.contains("zeb-")) return true
                } else if (tok == "speaker") {
                    if (SPEAKER_WORD_BOUNDARY_REGEX.containsMatchIn(normalizedName)) {
                        return true
                    }
                } else if (normalizedName.contains(tok)) {
                    return true
                }
            }
            return false
        }

        fun hasBusPaToken(normalizedName: String): Boolean =
            BUS_PA_BOUNDARY_REGEX.containsMatchIn(normalizedName)

        fun hasExplicitCarAudioToken(normalizedName: String, bluetoothDeviceClass: Int? = null): Boolean {
            if (bluetoothDeviceClass == BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO) return true
            if (normalizedName.isBlank()) return false
            return CAR_AUDIO_BOUNDARY_REGEX.containsMatchIn(normalizedName)
        }

        fun hasHomeTheaterToken(normalizedName: String): Boolean =
            HOME_THEATER_BOUNDARY_REGEX.containsMatchIn(normalizedName)

        fun hasOverEarIemToken(normalizedName: String, bluetoothDeviceClass: Int? = null): Boolean {
            if (bluetoothDeviceClass == BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES) return true
            if (normalizedName.isBlank()) return false
            return OVER_EAR_BOUNDARY_REGEX.containsMatchIn(normalizedName)
        }

        fun outputKindForCategory(
            category: DeviceCategory100M,
            currentTarget: AudioTarget,
            rawType: Int
        ): ConnectedOutputKind {
            if (category == DeviceCategory100M.PHONE_SPEAKER) {
                return ConnectedOutputKind.PHONE_SPEAKER
            }
            if (currentTarget == AudioTarget.WIRED_USB) {
                return if (rawType == AudioDeviceInfo.TYPE_USB_HEADSET ||
                    rawType == AudioDeviceInfo.TYPE_USB_DEVICE ||
                    rawType == AudioDeviceInfo.TYPE_USB_ACCESSORY
                ) {
                    ConnectedOutputKind.USB_DAC
                } else {
                    ConnectedOutputKind.WIRED_HEADPHONES
                }
            }
            return when (category) {
                DeviceCategory100M.PARTY_SPEAKER,
                DeviceCategory100M.CAR_AUDIO,
                DeviceCategory100M.BUS_PA_SYSTEM,
                DeviceCategory100M.HOME_THEATER -> ConnectedOutputKind.BLUETOOTH_SPEAKER
                DeviceCategory100M.TWS_EARBUDS,
                DeviceCategory100M.OVER_EAR_IEM -> ConnectedOutputKind.BLUETOOTH_HEADPHONES
                DeviceCategory100M.PHONE_SPEAKER -> ConnectedOutputKind.PHONE_SPEAKER
            }
        }

        fun uiTypeLabelFor(
            category: DeviceCategory100M,
            target: AudioTarget,
            kind: ConnectedOutputKind
        ): String = when (category) {
            DeviceCategory100M.PHONE_SPEAKER -> "Phone Speaker"
            DeviceCategory100M.TWS_EARBUDS -> "Bluetooth Earbuds / Headphones"
            DeviceCategory100M.OVER_EAR_IEM -> if (target == AudioTarget.WIRED_USB || kind == ConnectedOutputKind.USB_DAC || kind == ConnectedOutputKind.WIRED_HEADPHONES) {
                "Wired / USB DAC"
            } else {
                "Bluetooth Earbuds / Headphones"
            }
            DeviceCategory100M.PARTY_SPEAKER -> "Bluetooth Speaker"
            DeviceCategory100M.CAR_AUDIO -> "Car Audio"
            DeviceCategory100M.BUS_PA_SYSTEM -> "Bus / PA System"
            DeviceCategory100M.HOME_THEATER -> "Home Theater"
        }

        fun classifyDevice(
            detected: DetectedOutputDevice,
            manualOverrides: Map<String, DeviceCategory100M> = emptyMap()
        ): DeviceClassification {
            val normName = normalizeDeviceKey(detected.deviceName)
            val rawType = detected.rawType
            val btClass = detected.bluetoothDeviceClass

            // 1. Saved Manual Override First (always wins for exact normalized productName)
            val overrideCategory = manualOverrides[normName]
            if (overrideCategory != null) {
                val mappedKind = outputKindForCategory(overrideCategory, detected.target, rawType)
                return DeviceClassification(
                    category = overrideCategory,
                    outputKind = mappedKind,
                    uiTypeLabel = uiTypeLabelFor(overrideCategory, detected.target, mappedKind),
                    isManualOverride = true,
                    reason = "Manual device-type override"
                )
            }

            // Built-in phone speaker shortcut (never trigger when target is BLUETOOTH or WIRED_USB)
            if (detected.target == AudioTarget.PHONE_SPEAKER ||
                (detected.kind == ConnectedOutputKind.PHONE_SPEAKER && rawType == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
            ) {
                return DeviceClassification(
                    category = DeviceCategory100M.PHONE_SPEAKER,
                    outputKind = ConnectedOutputKind.PHONE_SPEAKER,
                    uiTypeLabel = "Phone Speaker",
                    isManualOverride = false,
                    reason = "Phone internal speaker hardware"
                )
            }

            // 2. Strict Speaker-First Priority (PARTY_SPEAKER / BLUETOOTH_SPEAKER) BEFORE CAR_AUDIO
            if (hasSpeakerPriorityToken(normName)) {
                return DeviceClassification(
                    category = DeviceCategory100M.PARTY_SPEAKER,
                    outputKind = ConnectedOutputKind.BLUETOOTH_SPEAKER,
                    uiTypeLabel = "Bluetooth Speaker",
                    isManualOverride = false,
                    reason = "Speaker-first acoustic priority"
                )
            }

            // Explicit Bus / Coach / PA system
            if (hasBusPaToken(normName)) {
                return DeviceClassification(
                    category = DeviceCategory100M.BUS_PA_SYSTEM,
                    outputKind = ConnectedOutputKind.BLUETOOTH_SPEAKER,
                    uiTypeLabel = "Bus / PA System",
                    isManualOverride = false,
                    reason = "Bus/PA hardware match"
                )
            }

            // 3. Tighten CAR_AUDIO matching (only BluetoothClass AUDIO_VIDEO_CAR_AUDIO or explicit car/head-unit tokens)
            if (hasExplicitCarAudioToken(normName, btClass)) {
                return DeviceClassification(
                    category = DeviceCategory100M.CAR_AUDIO,
                    outputKind = ConnectedOutputKind.BLUETOOTH_SPEAKER,
                    uiTypeLabel = "Car Audio",
                    isManualOverride = false,
                    reason = "Automotive head-unit match"
                )
            }

            // Home theater / monitor tokens
            if (hasHomeTheaterToken(normName)) {
                return DeviceClassification(
                    category = DeviceCategory100M.HOME_THEATER,
                    outputKind = ConnectedOutputKind.BLUETOOTH_SPEAKER,
                    uiTypeLabel = "Home Theater",
                    isManualOverride = false,
                    reason = "Home theater match"
                )
            }

            // USB / Wired direct routes
            if (detected.target == AudioTarget.WIRED_USB ||
                rawType == AudioDeviceInfo.TYPE_USB_HEADSET ||
                rawType == AudioDeviceInfo.TYPE_USB_DEVICE ||
                rawType == AudioDeviceInfo.TYPE_USB_ACCESSORY ||
                rawType == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                rawType == AudioDeviceInfo.TYPE_WIRED_HEADSET
            ) {
                val wiredKind = if (rawType == AudioDeviceInfo.TYPE_USB_HEADSET ||
                    rawType == AudioDeviceInfo.TYPE_USB_DEVICE ||
                    rawType == AudioDeviceInfo.TYPE_USB_ACCESSORY ||
                    ConnectedOutputKind.isUsbDacName(normName)
                ) {
                    ConnectedOutputKind.USB_DAC
                } else {
                    ConnectedOutputKind.WIRED_HEADPHONES
                }
                return DeviceClassification(
                    category = DeviceCategory100M.OVER_EAR_IEM,
                    outputKind = wiredKind,
                    uiTypeLabel = "Wired / USB DAC",
                    isManualOverride = false,
                    reason = "Wired/USB DAC route"
                )
            }

            // BLE Speaker hardware type or BluetoothClass loudspeaker
            val isBleSpeaker = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                rawType == AudioDeviceInfo.TYPE_BLE_SPEAKER
            if (isBleSpeaker || btClass == BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER) {
                return DeviceClassification(
                    category = DeviceCategory100M.PARTY_SPEAKER,
                    outputKind = ConnectedOutputKind.BLUETOOTH_SPEAKER,
                    uiTypeLabel = "Bluetooth Speaker",
                    isManualOverride = false,
                    reason = "Bluetooth speaker hardware class"
                )
            }

            // Over-ear / IEM / Studio BluetoothClass headphones
            if (hasOverEarIemToken(normName, btClass)) {
                return DeviceClassification(
                    category = DeviceCategory100M.OVER_EAR_IEM,
                    outputKind = ConnectedOutputKind.BLUETOOTH_HEADPHONES,
                    uiTypeLabel = "Bluetooth Earbuds / Headphones",
                    isManualOverride = false,
                    reason = "Over-ear/IEM headphones match"
                )
            }

            // 4. Generic Bluetooth fallback (after stripping stop-words like "bluetooth", "audio", "device", "media"):
            // unknown TYPE_BLUETOOTH_A2DP / TYPE_BLE_HEADSET defaults strictly to TWS_EARBUDS (never CAR_AUDIO).
            return DeviceClassification(
                category = DeviceCategory100M.TWS_EARBUDS,
                outputKind = ConnectedOutputKind.BLUETOOTH_HEADPHONES,
                uiTypeLabel = "Bluetooth Earbuds / Headphones",
                isManualOverride = false,
                reason = if (stripGenericAudioStopWords(normName).isEmpty()) {
                    "Generic Bluetooth fallback -> Earbuds / Headphones"
                } else {
                    "TWS / Bluetooth Earbuds default"
                }
            )
        }
    }
}
