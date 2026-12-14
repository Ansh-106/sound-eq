package com.example.dsp

import com.example.model.AudioTarget
import com.example.model.BetaDspMode
import com.example.model.ConnectedOutputKind
import com.example.model.DeviceCategory100M
import com.example.model.DeviceProfile
import com.example.model.EqBandHelper
import com.example.model.MasterDspMode
import com.example.model.PeqBand
import com.example.model.PeqFilterType
import com.example.model.SpatialRenderMode
import kotlin.math.roundToInt

/**
 * Layer 2 Full-Stack Hardware Device Calibration Engine (`DeviceCalibrationEngine`):
 *
 * Calibrates all 7 hardware classes with zero heap churn:
 * 1. `PHONE_SPEAKER` (Micro-driver protection `< 90 Hz`, 400–900 Hz boxy resonance cut, 2.5–6.5 kHz de-harshing, `Speaker XTC Micro`, `flowLrDeltaCapDb = 1.2 dB`)
 * 2. `PARTY_SPEAKER` (`Boult BassBox Q60`, JBL Flip/Charge/Xtreme/PartyBox, boAt Stone -> `Speaker XTC Wide`, 140–220 Hz cabinet boom cut, 55–85 Hz punch, `flowLrDeltaCapDb = 1.8 dB`)
 * 3. `BLUETOOTH_EARBUDS` (`TWS_EARBUDS` -> `Binaural HRTF`, Harman in-ear pinna contour, 135 Hz mono sub anchor, `flowLrDeltaCapDb = 2.6 dB`)
 * 4. `HEADPHONES` (`OVER_EAR_IEM` Bluetooth/Wired -> `Binaural HRTF`, full 20 Hz–20 kHz extension, `flowLrDeltaCapDb = 2.6 dB`)
 * 5. `USB_DAC` (`ConnectedOutputKind.USB_DAC` -> reference linear headroom, low-distortion M/S imaging, `-0.3 dBTP` ceiling, `flowLrDeltaCapDb = 2.6 dB`)
 * 6. `CAR_AUDIO` (Cabin standing-wave notch at 125–180 Hz, road-noise vocal projection at 1.5–3.5 kHz, `Speaker XTC Wide`, `flowLrDeltaCapDb = 2.0 dB`)
 * 7. `HOME_THEATER` / `BUS_PA_SYSTEM` (`Hybrid HRTF+XTC` / `Speaker XTC Wide`, LFE sub management, horn de-harshing on PA, `flowLrDeltaCapDb = 2.2 dB`)
 */
object DeviceCalibrationEngine {

    enum class HardwareClass(
        val id: String,
        val displayLabel: String,
        val category100M: DeviceCategory100M
    ) {
        PHONE_SPEAKER("phone_speaker", "Phone Internal Speaker", DeviceCategory100M.PHONE_SPEAKER),
        PARTY_SPEAKER("party_speaker", "Bluetooth Party / Portable Speaker", DeviceCategory100M.PARTY_SPEAKER),
        BLUETOOTH_EARBUDS("bt_earbuds", "TWS Bluetooth Earbuds", DeviceCategory100M.TWS_EARBUDS),
        HEADPHONES("headphones", "Over-Ear Headphones / IEM", DeviceCategory100M.OVER_EAR_IEM),
        USB_DAC("usb_dac", "Audiophile USB-C DAC / Dongle", DeviceCategory100M.OVER_EAR_IEM),
        CAR_AUDIO("car_audio", "Automotive Cabin / Head Unit", DeviceCategory100M.CAR_AUDIO),
        HOME_THEATER_PA("home_theater_pa", "Home Theater / PA System", DeviceCategory100M.HOME_THEATER)
    }

    data class SoundSeparationCrossoverSpec(
        val subBassCrossoverHz: Int,
        val vocalLowHz: Int,
        val vocalHighHz: Int,
        val airCornerHz: Int,
        val vocalCenterGainScale: Float,
        val subAnchorGainScale: Float,
        val instrumentPanScale: Float,
        val airSurroundScale: Float
    )

    data class FullStackDeviceCalibration(
        val hardwareClass: HardwareClass,
        val category100M: DeviceCategory100M,
        val outputKind: ConnectedOutputKind,
        val recommendedSpatialMode: SpatialRenderMode,
        val recommendedMasterDsp: MasterDspMode,
        val recommendedBetaDsp: BetaDspMode,
        val subMonoCutoffHz: Int,
        val resonanceCutHz: Int,
        val resonanceCutDb: Float,
        val upperMidDeHarshDb: Float,
        val msImagerWidth: Float,
        val stereoVocalCenterFocus: Float,
        val subExciterAmount: Float,
        val multibandGlueAmount: Float,
        val transientPunchAmount: Float,
        val limiterCeilingDb: Float,
        val spatialWidth: Float,
        val spatialDepth: Float,
        val spatialRoomSize: Float,
        val spatialDeHarshAmount: Float,
        val flowLrDeltaCapDb: Float,
        val speakerProtectionRequired: Boolean,
        val crossoverSpec: SoundSeparationCrossoverSpec
    )

    fun resolveHardwareClass(
        category: DeviceCategory100M,
        outputKind: ConnectedOutputKind,
        effectiveTarget: AudioTarget = AudioTarget.AUTO
    ): HardwareClass {
        if (effectiveTarget == AudioTarget.PHONE_SPEAKER ||
            category == DeviceCategory100M.PHONE_SPEAKER ||
            outputKind == ConnectedOutputKind.PHONE_SPEAKER
        ) {
            return HardwareClass.PHONE_SPEAKER
        }
        if (outputKind == ConnectedOutputKind.USB_DAC) {
            return HardwareClass.USB_DAC
        }
        return when (category) {
            DeviceCategory100M.PHONE_SPEAKER -> HardwareClass.PHONE_SPEAKER
            DeviceCategory100M.PARTY_SPEAKER -> HardwareClass.PARTY_SPEAKER
            DeviceCategory100M.TWS_EARBUDS -> HardwareClass.BLUETOOTH_EARBUDS
            DeviceCategory100M.OVER_EAR_IEM -> HardwareClass.HEADPHONES
            DeviceCategory100M.CAR_AUDIO -> HardwareClass.CAR_AUDIO
            DeviceCategory100M.BUS_PA_SYSTEM,
            DeviceCategory100M.HOME_THEATER -> HardwareClass.HOME_THEATER_PA
        }
    }

    fun getCalibrationSpec(
        category: DeviceCategory100M,
        outputKind: ConnectedOutputKind,
        effectiveTarget: AudioTarget = AudioTarget.AUTO,
        dolbySynergyActive: Boolean = false
    ): FullStackDeviceCalibration {
        val hwClass = resolveHardwareClass(category, outputKind, effectiveTarget)
        val rawSpec = when (hwClass) {
            HardwareClass.PHONE_SPEAKER -> FullStackDeviceCalibration(
                hardwareClass = hwClass,
                category100M = DeviceCategory100M.PHONE_SPEAKER,
                outputKind = ConnectedOutputKind.PHONE_SPEAKER,
                recommendedSpatialMode = SpatialRenderMode.CROSSTALK_CANCEL,
                recommendedMasterDsp = MasterDspMode.VOCAL_CLARITY,
                recommendedBetaDsp = BetaDspMode.MICRO_HAAS_360,
                subMonoCutoffHz = 148,
                resonanceCutHz = 620,
                resonanceCutDb = -2.2f,
                upperMidDeHarshDb = -1.6f,
                msImagerWidth = 1.12f,
                stereoVocalCenterFocus = 0.78f,
                subExciterAmount = 0.22f,
                multibandGlueAmount = 0.42f,
                transientPunchAmount = 0.34f,
                limiterCeilingDb = -0.5f,
                spatialWidth = 1.18f,
                spatialDepth = 0.44f,
                spatialRoomSize = 0.18f,
                spatialDeHarshAmount = 0.74f,
                flowLrDeltaCapDb = 1.2f,
                speakerProtectionRequired = true,
                crossoverSpec = SoundSeparationCrossoverSpec(
                    subBassCrossoverHz = 150,
                    vocalLowHz = 320,
                    vocalHighHz = 3400,
                    airCornerHz = 7000,
                    vocalCenterGainScale = 1.14f,
                    subAnchorGainScale = 0.72f,
                    instrumentPanScale = 0.85f,
                    airSurroundScale = 0.92f
                )
            )

            HardwareClass.PARTY_SPEAKER -> FullStackDeviceCalibration(
                hardwareClass = hwClass,
                category100M = DeviceCategory100M.PARTY_SPEAKER,
                outputKind = ConnectedOutputKind.BLUETOOTH_SPEAKER,
                recommendedSpatialMode = SpatialRenderMode.CROSSTALK_CANCEL,
                recommendedMasterDsp = MasterDspMode.CLUB_PUNCH,
                recommendedBetaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                subMonoCutoffHz = 142,
                resonanceCutHz = 180,
                resonanceCutDb = -1.8f,
                upperMidDeHarshDb = -0.9f,
                msImagerWidth = 1.24f,
                stereoVocalCenterFocus = 0.72f,
                subExciterAmount = 0.54f,
                multibandGlueAmount = 0.46f,
                transientPunchAmount = 0.58f,
                limiterCeilingDb = -0.5f,
                spatialWidth = 1.34f,
                spatialDepth = 0.52f,
                spatialRoomSize = 0.24f,
                spatialDeHarshAmount = 0.64f,
                flowLrDeltaCapDb = 1.8f,
                speakerProtectionRequired = true,
                crossoverSpec = SoundSeparationCrossoverSpec(
                    subBassCrossoverHz = 140,
                    vocalLowHz = 280,
                    vocalHighHz = 3600,
                    airCornerHz = 6500,
                    vocalCenterGainScale = 1.08f,
                    subAnchorGainScale = 1.22f,
                    instrumentPanScale = 1.12f,
                    airSurroundScale = 1.10f
                )
            )

            HardwareClass.BLUETOOTH_EARBUDS -> FullStackDeviceCalibration(
                hardwareClass = hwClass,
                category100M = DeviceCategory100M.TWS_EARBUDS,
                outputKind = ConnectedOutputKind.BLUETOOTH_HEADPHONES,
                recommendedSpatialMode = SpatialRenderMode.BINAURAL,
                recommendedMasterDsp = MasterDspMode.STUDIO_GLUE,
                recommendedBetaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                subMonoCutoffHz = 135,
                resonanceCutHz = 320,
                resonanceCutDb = -1.2f,
                upperMidDeHarshDb = -1.1f,
                msImagerWidth = 1.22f,
                stereoVocalCenterFocus = 0.74f,
                subExciterAmount = 0.46f,
                multibandGlueAmount = 0.36f,
                transientPunchAmount = 0.46f,
                limiterCeilingDb = -0.5f,
                spatialWidth = 1.28f,
                spatialDepth = 0.56f,
                spatialRoomSize = 0.24f,
                spatialDeHarshAmount = 0.62f,
                flowLrDeltaCapDb = 2.6f,
                speakerProtectionRequired = false,
                crossoverSpec = SoundSeparationCrossoverSpec(
                    subBassCrossoverHz = 135,
                    vocalLowHz = 260,
                    vocalHighHz = 3800,
                    airCornerHz = 6200,
                    vocalCenterGainScale = 1.10f,
                    subAnchorGainScale = 1.15f,
                    instrumentPanScale = 1.20f,
                    airSurroundScale = 1.18f
                )
            )

            HardwareClass.HEADPHONES -> FullStackDeviceCalibration(
                hardwareClass = hwClass,
                category100M = DeviceCategory100M.OVER_EAR_IEM,
                outputKind = outputKind,
                recommendedSpatialMode = SpatialRenderMode.BINAURAL,
                recommendedMasterDsp = MasterDspMode.STUDIO_GLUE,
                recommendedBetaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                subMonoCutoffHz = 128,
                resonanceCutHz = 250,
                resonanceCutDb = -1.0f,
                upperMidDeHarshDb = -0.8f,
                msImagerWidth = 1.26f,
                stereoVocalCenterFocus = 0.70f,
                subExciterAmount = 0.38f,
                multibandGlueAmount = 0.32f,
                transientPunchAmount = 0.44f,
                limiterCeilingDb = -0.5f,
                spatialWidth = 1.32f,
                spatialDepth = 0.60f,
                spatialRoomSize = 0.26f,
                spatialDeHarshAmount = 0.58f,
                flowLrDeltaCapDb = 2.6f,
                speakerProtectionRequired = false,
                crossoverSpec = SoundSeparationCrossoverSpec(
                    subBassCrossoverHz = 128,
                    vocalLowHz = 240,
                    vocalHighHz = 4000,
                    airCornerHz = 6000,
                    vocalCenterGainScale = 1.06f,
                    subAnchorGainScale = 1.12f,
                    instrumentPanScale = 1.24f,
                    airSurroundScale = 1.22f
                )
            )

            HardwareClass.USB_DAC -> FullStackDeviceCalibration(
                hardwareClass = hwClass,
                category100M = DeviceCategory100M.OVER_EAR_IEM,
                outputKind = ConnectedOutputKind.USB_DAC,
                recommendedSpatialMode = SpatialRenderMode.BINAURAL,
                recommendedMasterDsp = MasterDspMode.REFERENCE_LINEAR,
                recommendedBetaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                subMonoCutoffHz = 124,
                resonanceCutHz = 240,
                resonanceCutDb = -0.7f,
                upperMidDeHarshDb = -0.5f,
                msImagerWidth = 1.20f,
                stereoVocalCenterFocus = 0.72f,
                subExciterAmount = 0.26f,
                multibandGlueAmount = 0.24f,
                transientPunchAmount = 0.38f,
                limiterCeilingDb = -0.4f,
                spatialWidth = 1.26f,
                spatialDepth = 0.58f,
                spatialRoomSize = 0.22f,
                spatialDeHarshAmount = 0.52f,
                flowLrDeltaCapDb = 2.6f,
                speakerProtectionRequired = false,
                crossoverSpec = SoundSeparationCrossoverSpec(
                    subBassCrossoverHz = 124,
                    vocalLowHz = 230,
                    vocalHighHz = 4200,
                    airCornerHz = 6000,
                    vocalCenterGainScale = 1.05f,
                    subAnchorGainScale = 1.08f,
                    instrumentPanScale = 1.25f,
                    airSurroundScale = 1.24f
                )
            )

            HardwareClass.CAR_AUDIO -> FullStackDeviceCalibration(
                hardwareClass = hwClass,
                category100M = DeviceCategory100M.CAR_AUDIO,
                outputKind = ConnectedOutputKind.BLUETOOTH_SPEAKER,
                recommendedSpatialMode = SpatialRenderMode.CROSSTALK_CANCEL,
                recommendedMasterDsp = MasterDspMode.CLUB_PUNCH,
                recommendedBetaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                subMonoCutoffHz = 140,
                resonanceCutHz = 160,
                resonanceCutDb = -2.1f,
                upperMidDeHarshDb = -0.9f,
                msImagerWidth = 1.22f,
                stereoVocalCenterFocus = 0.78f,
                subExciterAmount = 0.50f,
                multibandGlueAmount = 0.44f,
                transientPunchAmount = 0.52f,
                limiterCeilingDb = -0.5f,
                spatialWidth = 1.30f,
                spatialDepth = 0.54f,
                spatialRoomSize = 0.22f,
                spatialDeHarshAmount = 0.62f,
                flowLrDeltaCapDb = 2.0f,
                speakerProtectionRequired = true,
                crossoverSpec = SoundSeparationCrossoverSpec(
                    subBassCrossoverHz = 140,
                    vocalLowHz = 280,
                    vocalHighHz = 3600,
                    airCornerHz = 6400,
                    vocalCenterGainScale = 1.18f,
                    subAnchorGainScale = 1.18f,
                    instrumentPanScale = 1.10f,
                    airSurroundScale = 1.12f
                )
            )

            HardwareClass.HOME_THEATER_PA -> {
                val isBusPa = category == DeviceCategory100M.BUS_PA_SYSTEM
                FullStackDeviceCalibration(
                    hardwareClass = hwClass,
                    category100M = category,
                    outputKind = ConnectedOutputKind.BLUETOOTH_SPEAKER,
                    recommendedSpatialMode = if (isBusPa) SpatialRenderMode.CROSSTALK_CANCEL else SpatialRenderMode.HYBRID_HRTF_XTC,
                    recommendedMasterDsp = if (isBusPa) MasterDspMode.CLUB_PUNCH else MasterDspMode.CINEMA_SURROUND,
                    recommendedBetaDsp = if (isBusPa) BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH else BetaDspMode.MICRO_HAAS_360,
                    subMonoCutoffHz = 138,
                    resonanceCutHz = if (isBusPa) 220 else 150,
                    resonanceCutDb = if (isBusPa) -1.9f else -1.4f,
                    upperMidDeHarshDb = if (isBusPa) -1.8f else -0.8f,
                    msImagerWidth = 1.28f,
                    stereoVocalCenterFocus = 0.76f,
                    subExciterAmount = 0.48f,
                    multibandGlueAmount = 0.44f,
                    transientPunchAmount = 0.52f,
                    limiterCeilingDb = -0.5f,
                    spatialWidth = 1.38f,
                    spatialDepth = 0.64f,
                    spatialRoomSize = 0.28f,
                    spatialDeHarshAmount = if (isBusPa) 0.74f else 0.60f,
                    flowLrDeltaCapDb = 2.2f,
                    speakerProtectionRequired = true,
                    crossoverSpec = SoundSeparationCrossoverSpec(
                        subBassCrossoverHz = 138,
                        vocalLowHz = 260,
                        vocalHighHz = 3800,
                        airCornerHz = 6200,
                        vocalCenterGainScale = 1.16f,
                        subAnchorGainScale = 1.20f,
                        instrumentPanScale = 1.16f,
                        airSurroundScale = 1.22f
                    )
                )
            }
        }

        if (!dolbySynergyActive) return rawSpec
        return rawSpec.copy(
            msImagerWidth = HardwareDspController.remapDolbyWidth(rawSpec.msImagerWidth),
            spatialWidth = HardwareDspController.remapDolbyWidth(rawSpec.spatialWidth),
            spatialRoomSize = HardwareDspController.remapDolbyRoom(rawSpec.spatialRoomSize),
            subMonoCutoffHz = rawSpec.subMonoCutoffHz.coerceAtMost(140),
            flowLrDeltaCapDb = rawSpec.flowLrDeltaCapDb.coerceAtMost(1.5f)
        )
    }

    /**
     * Applies full-stack hardware calibration to a [DeviceProfile] while preserving locked PEQ bands,
     * Pin-ON enhancer flags, and Zero Volume-Dip preamp bounds (`-2.0..0.0 dB`).
     */
    fun applyCalibrationToProfile(
        profile: DeviceProfile,
        spec: FullStackDeviceCalibration,
        lockedPeqBands: Set<Int> = emptySet(),
        userPinnedBassBoost: Boolean = false,
        userPinnedVocalClarity: Boolean = false,
        userPinnedTrebleAir: Boolean = false,
        userPinnedSpeakerProtection: Boolean = false,
        dolbySynergyActive: Boolean = false
    ): DeviceProfile {
        val gainCap = if (dolbySynergyActive) 3.5f else 12.0f
        val basePeq = if (profile.peqBands.isNotEmpty()) {
            profile.peqBands
        } else {
            EqBandHelper.defaultPeqBandsFrom(profile.bands)
        }
        val calibratedPeq = basePeq.mapIndexed { idx, band ->
            if (idx in lockedPeqBands) {
                band
            } else {
                val safeBaseGain = if (band.gainDb.isFinite()) band.gainDb else 0f
                val adjGain = when {
                    spec.hardwareClass == HardwareClass.PHONE_SPEAKER && idx == 0 ->
                        (safeBaseGain - 1.4f).coerceIn(-gainCap, 0.5f)
                    spec.hardwareClass == HardwareClass.PHONE_SPEAKER && idx == 4 ->
                        (safeBaseGain + spec.resonanceCutDb * 0.45f).coerceIn(-gainCap, gainCap)
                    spec.hardwareClass == HardwareClass.CAR_AUDIO && idx == 2 ->
                        (safeBaseGain + spec.resonanceCutDb * 0.40f).coerceIn(-gainCap, gainCap)
                    else -> safeBaseGain.coerceIn(-gainCap, gainCap)
                }
                val filterType = when (idx) {
                    0 -> PeqFilterType.LOW_SHELF
                    basePeq.lastIndex -> PeqFilterType.HIGH_SHELF
                    else -> band.filterType
                }
                band.copy(
                    gainDb = ((adjGain * 10f).roundToInt() / 10f).coerceIn(-gainCap, gainCap),
                    filterType = filterType
                )
            }
        }.let { EqBandHelper.enforceAscendingFrequencies(it) }

        val safeLimiter = if (profile.limiterCeilingDb.isFinite()) profile.limiterCeilingDb else spec.limiterCeilingDb
        val safePreamp = if (profile.preampDb.isFinite()) profile.preampDb else -1.0f
        return profile.copy(
            peqBands = calibratedPeq,
            subMonoCutoffHz = spec.subMonoCutoffHz,
            spatialDeHarshAmount = spec.spatialDeHarshAmount,
            limiterCeilingDb = minOf(safeLimiter, spec.limiterCeilingDb).coerceIn(-2.0f, -0.3f),
            preampDb = safePreamp.coerceIn(-2.0f, 0.0f),
            bassBoost = if (userPinnedBassBoost) true else profile.bassBoost,
            vocalClarity = if (userPinnedVocalClarity) true else profile.vocalClarity,
            trebleAir = if (userPinnedTrebleAir) true else profile.trebleAir,
            speakerProtection = if (userPinnedSpeakerProtection || spec.speakerProtectionRequired) true else profile.speakerProtection
        )
    }
}
