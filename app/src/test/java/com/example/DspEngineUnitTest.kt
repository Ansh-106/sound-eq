package com.example

import com.example.data.StudioStorageRepository
import com.example.dsp.CentroidBankEngine
import com.example.dsp.CoreTenBandDspEngine
import com.example.dsp.DeviceAcousticManifold100M
import com.example.dsp.GeminiCloudAdvisor
import com.example.dsp.HardwareDspController
import com.example.dsp.MappedLutBankReader
import com.example.dsp.Master360MotionEngine
import com.example.dsp.SongIqEngine
import com.example.model.AudioTarget
import com.example.model.BetaDspMode
import com.example.model.ConnectedOutputKind
import com.example.model.DeviceCategory100M
import com.example.model.DeviceProfile
import com.example.model.DspSource
import com.example.model.EqBandHelper
import com.example.model.MasterDspMode
import com.example.model.MediaTrackInfo
import com.example.model.MidShiftSensitivity
import com.example.model.PeqBand
import com.example.model.PeqFilterType
import com.example.model.SpatialRenderMode
import com.example.model.SpeakerCoordinate
import com.example.model.SpeakerNode
import com.example.model.StudioPreset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class DspEngineUnitTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun mappedLutBankReader_blocksPathTraversal_andClampsBoundsSafely() {
        val root = tempFolder.newFolder("safe_root")
        val outside = tempFolder.newFile("outside_bank.bin")
        outside.writeBytes(ByteArray(64) { 1 })

        assertThrows(SecurityException::class.java) {
            MappedLutBankReader.openFile(
                file = File(root, "../outside_bank.bin"),
                allowedRootDir = root,
                expectedMagic = "DSP2",
                expectedMinBytes = 16L
            )
        }

        val validFile = File(root, "valid_bank.bin")
        val bytes = ByteArray(64) { it.toByte() }
        bytes[0] = 'D'.code.toByte()
        bytes[1] = 'S'.code.toByte()
        bytes[2] = 'P'.code.toByte()
        bytes[3] = '2'.code.toByte()
        validFile.writeBytes(bytes)

        MappedLutBankReader.openFile(
            file = validFile,
            allowedRootDir = root,
            expectedMagic = "DSP2",
            expectedMinBytes = 64L
        ).use { reader ->
            assertEquals(64, reader.capacity)
            assertEquals('D'.code.toByte(), reader.getByteAt(-999))
            assertEquals(63.toByte(), reader.getByteAt(999999))
            val scratch = ByteArray(4)
            assertEquals(4, reader.readBytesInto(0, scratch, 4))
            assertEquals('D'.code.toByte(), scratch[0])
            assertEquals('2'.code.toByte(), scratch[3])
        }
    }

    @Test
    fun centroidBank_ai1_top8Retrieval_1mStereoBank_sub20msSearch_and10SlotCooldown() {
        val dir = tempFolder.newFolder("banks")
        CentroidBankEngine(dir).use { engine ->
            engine.ensureInitialized()
            assertTrue("Bank engine must report ready", engine.isReady)
            assertEquals(65536, engine.dspTotalRecords)
            assertEquals(16384, engine.eqTotalRecords)
            assertEquals(32768, engine.stereoTotalRecords)

            val query = floatArrayOf(1.6f, 1.4f, 0.8f, 0.7f, 0.9f, 1.1f, 1.3f)
            repeat(3) {
                engine.retrieveTopDspCandidates(query, AudioTarget.BLUETOOTH.devCode)
                engine.searchEqLutBank(query)
                engine.searchStereoPreLayoutBank(query, AudioTarget.BLUETOOTH.devCode)
            }
            engine.resetCooldowns()

            val seenClusters = mutableSetOf<Int>()
            repeat(10) {
                val top8 = engine.retrieveTopDspCandidates(query, AudioTarget.BLUETOOTH.devCode)
                assertEquals(CentroidBankEngine.TOP_K_CLUSTERS, top8.size)
                val best = top8.first()
                assertTrue(
                    "AI #1 Top-8 search must finish under 20 ms, was ${best.searchTimeMs} ms",
                    best.searchTimeMs < 20.0f
                )
                assertTrue(
                    "Preamp must be clamped to -2.0..0.0 dB, was ${best.preampDb}",
                    best.preampDb in -2.0f..0.0f
                )
                assertEquals(-0.5f, best.limiterCeilingDb, 0.01f)
                val eqMatch = engine.searchEqLutBank(query)
                assertEquals(10, eqMatch.bands.size)
                assertTrue(
                    "EQ LUT search must finish under 20 ms, was ${eqMatch.searchTimeMs} ms",
                    eqMatch.searchTimeMs < 20.0f
                )
                val stereoMatch = engine.searchStereoPreLayoutBank(query, AudioTarget.BLUETOOTH.devCode)
                assertTrue("1M Stereo Pre-Layout name must be non-blank", stereoMatch.layoutName.isNotBlank())
                assertTrue(
                    "1M Stereo search must finish under 20 ms (was ${stereoMatch.searchTimeMs} ms)",
                    stereoMatch.searchTimeMs < 20.0f
                )
                seenClusters.add(eqMatch.clusterId)
            }
            assertTrue(
                "10-slot cooldown must prevent 2-3 preset looping (unique clusters=${seenClusters.size})",
                seenClusters.size >= 8
            )
            assertEquals(10, engine.getRecentDspClusterIds().size)
        }
    }

    @Test
    fun tripleAiSongIqEngine_allAiSurfaces_manualOverrides_andMidShiftAcrossSensitivities() {
        val dir = tempFolder.newFolder("songiq_banks")
        CentroidBankEngine(dir).use { bank ->
            val iq = SongIqEngine(bank)
            val manualProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
                masterDsp = MasterDspMode.CINEMA_SURROUND,
                betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                spatialWidth = 1.75f,
                stereoLayoutName = "Manual Studio Stage",
                customRoute = listOf("MASTER", "L", "R", "SUB")
            )
            val userPresets = listOf(
                StudioPreset(
                    id = "user_neon",
                    title = "Neon Synthwave Master",
                    subtitle = "User custom synthwave contour",
                    category = "User",
                    bands = listOf(3.0f, 2.5f, 1.0f, -1.0f, -0.5f, 1.0f, 2.0f, 1.5f, 1.0f, 2.0f),
                    preampDb = -1.1f,
                    masterDsp = MasterDspMode.CONCERT_HALL_3D,
                    betaDsp = BetaDspMode.MICRO_HAAS_360,
                    isUserPreset = true
                )
            )
            val track = MediaTrackInfo(title = "Midnight Synthwave", artist = "Neon Pulse", isPlaying = true)

            // 1. NaN / Infinity safety + Zero Snap-Back when all manual overrides are locked
            val hostileFft = floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0.8f, 1.0f, 1.1f, 0.9f)
            val lockedRes = iq.synthesizeForTrack(
                track = track,
                effectiveTarget = AudioTarget.BLUETOOTH,
                currentProfile = manualProfile,
                fft7 = hostileFft,
                userOverrodeMaster = true,
                userOverrodeBeta = true,
                userOverrodeSpatial = true,
                userOverrodeStereo = true,
                userPresets = userPresets
            )
            assertEquals(10, lockedRes.bands.size)
            assertTrue(lockedRes.bands.all { it.isFinite() })
            assertTrue("Preamp must be clamped -2.0..0.0 dB", lockedRes.preampDb in -2.0f..0.0f)
            assertEquals(MasterDspMode.CINEMA_SURROUND, lockedRes.masterDsp)
            assertEquals(BetaDspMode.ANALOG_TUBE_WARMTH, lockedRes.betaDsp)
            assertEquals(1.75f, lockedRes.spatialWidth, 0.01f)
            assertEquals("Manual Studio Stage", lockedRes.stereoLayoutName)

            // 2. Unlocked -> AI accesses User Presets, 1M Stereo, 360° Spatial & Beta DSP cleanly
            val unlockedRes = iq.synthesizeForTrack(
                track = track,
                effectiveTarget = AudioTarget.BLUETOOTH,
                currentProfile = manualProfile,
                userOverrodeMaster = false,
                userOverrodeBeta = false,
                userOverrodeSpatial = false,
                userOverrodeStereo = false,
                userPresets = userPresets
            )
            assertTrue("Sub-bass mono anchor must stay 120..150 Hz", unlockedRes.subMonoCutoffHz in 120..150)
            assertTrue("Spatial de-harshing must be active", unlockedRes.spatialDeHarshAmount in 0.45f..0.85f)
            assertTrue("BT spatial width must stay cleanly clamped <= 1.42x", unlockedRes.spatialWidth <= 1.42f)
            assertTrue(unlockedRes.stereoLayoutName.startsWith("1M Stereo:"))

            // 3. Phone Speaker route clamping vs Bluetooth
            val spkRes = iq.synthesizeForTrack(
                track = track,
                effectiveTarget = AudioTarget.PHONE_SPEAKER,
                currentProfile = DeviceProfile.defaultFor(AudioTarget.PHONE_SPEAKER),
                userOverrodeMaster = false,
                userOverrodeBeta = false,
                userOverrodeSpatial = false,
                userOverrodeStereo = false
            )
            assertTrue("5M Phone-360 manifold must engage automatically on Phone Speaker", spkRes.phoneManifold5MActive)
            assertTrue(
                "Phone speaker spatial mode must use Speaker XTC Wide or Hybrid HRTF+XTC",
                spkRes.spatialMode == SpatialRenderMode.CROSSTALK_CANCEL || spkRes.spatialMode == SpatialRenderMode.HYBRID_HRTF_XTC
            )
            assertTrue("Phone speaker width must be clamped <= 1.24x", spkRes.spatialWidth <= 1.24f)
            assertTrue("Phone speaker room size must be clamped <= 0.25", spkRes.spatialRoomSize <= 0.25f)
            assertTrue("Phone speaker mono sub must stay <= 140 Hz", spkRes.subMonoCutoffHz <= 140)

            // 4. Mid-Song Changes (MID_SHIFT) across Slow, Normal, and Fast sensitivities
            for (sens in MidShiftSensitivity.entries) {
                iq.resetShiftHistory()
                // Verify aiAccessEnabled = false blocks mid-song shifts completely
                val calm = floatArrayOf(0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f)
                val drop = floatArrayOf(1.9f, 1.8f, 0.9f, 0.6f, 0.8f, 1.3f, 1.5f)
                for (i in 0 until 10) {
                    assertNull(
                        "AI Access OFF must block MID_SHIFT for ${sens.label}",
                        iq.onAudioSpectrumFrame(
                            fft7 = if (i < 4) calm else drop,
                            nowMs = 1000L + i * 4000L,
                            sensitivity = sens,
                            currentProfile = manualProfile,
                            effectiveTarget = AudioTarget.BLUETOOTH,
                            track = track,
                            userOverrodeMaster = false,
                            userOverrodeBeta = false,
                            aiAccessEnabled = false
                        )
                    )
                }

                // Now verify smooth, bounded MID_SHIFT when AI Access = ON
                iq.resetShiftHistory()
                for (i in 0 until 4) {
                    assertNull(
                        iq.onAudioSpectrumFrame(
                            fft7 = calm,
                            nowMs = 1000L + i * 300L,
                            sensitivity = sens,
                            currentProfile = manualProfile,
                            effectiveTarget = AudioTarget.BLUETOOTH,
                            track = track,
                            userOverrodeMaster = true,
                            userOverrodeBeta = true,
                            aiAccessEnabled = true
                        )
                    )
                }
                var shiftResult: SongIqEngine.AdaptationResult? = null
                for (i in 0 until 5) {
                    val r = iq.onAudioSpectrumFrame(
                        fft7 = drop,
                        nowMs = 6000L + i * sens.cooldownMs,
                        sensitivity = sens,
                        currentProfile = manualProfile,
                        effectiveTarget = AudioTarget.BLUETOOTH,
                        track = track,
                        userOverrodeMaster = true,
                        userOverrodeBeta = true,
                        aiAccessEnabled = true
                    )
                    if (r != null) shiftResult = r
                }
                assertNotNull("MID_SHIFT (${sens.label}) must trigger on genuine acoustic drop", shiftResult)
                assertTrue("MID_SHIFT (${sens.label}) bands must be finite", shiftResult!!.bands.all { it.isFinite() })
                assertTrue("MID_SHIFT (${sens.label}) preamp must stay clamped -2.0..0.0 dB", shiftResult.preampDb in -2.0f..0.0f)
                assertEquals(MasterDspMode.CINEMA_SURROUND, shiftResult.masterDsp)
                assertEquals(BetaDspMode.ANALOG_TUBE_WARMTH, shiftResult.betaDsp)
                for (b in 0 until 10) {
                    val delta = kotlin.math.abs(shiftResult.bands[b] - manualProfile.bands[b])
                    assertTrue(
                        "MID_SHIFT (${sens.label}) band $b must step smoothly without harsh spike (delta=$delta)",
                        delta <= 4.5f
                    )
                }
            }
        }
    }

    @Test
    fun hardwareDspController_allMasterAndBetaContoursAreDistinctBoundedAndDeHarshed() {
        val dsp = HardwareDspController()
        val ref = dsp.computePostEqContour(
            DeviceProfile(
                masterDsp = MasterDspMode.REFERENCE_LINEAR,
                betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                spatializerEnabled = false,
                msImagerEnabled = false
            )
        )
        for (master in MasterDspMode.entries) {
            for (beta in BetaDspMode.entries) {
                for (target in listOf(AudioTarget.PHONE_SPEAKER, AudioTarget.BLUETOOTH, AudioTarget.WIRED_USB)) {
                    val contour = dsp.computePostEqContour(
                        DeviceProfile(
                            masterDsp = master,
                            betaDsp = beta,
                            spatializerEnabled = true,
                            spatialWidth = 1.9f, // Intentionally extreme to verify route clamping
                            spatialRoomSize = 0.9f,
                            spatialDeHarshAmount = 0.75f
                        ),
                        effectiveTarget = target
                    )
                    assertEquals(6, contour.size)
                    for (g in contour) {
                        assertTrue("Post-EQ gain must be finite & safely bounded [-6, 6] dB", g.isFinite() && g in -6.0f..6.0f)
                    }
                    assertTrue(
                        "Upper-mid 6.5 kHz band must be de-harshed below 3.2 dB",
                        contour[4] <= 3.2f
                    )
                }
            }
        }
        val clubContour = dsp.computePostEqContour(
            DeviceProfile(masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS)
        )
        assertTrue("Club Punch + Dynamic Phase Bass must lift 60 Hz sub contour", clubContour[0] > ref[0])
        dsp.release()
    }

    @Test
    fun coreTenBandDspEngine_mappedByteBufferLookupAudioProcessingLimiterAndGeometry() {
        val dir = tempFolder.newFolder("core_dsp_mmap")
        CoreTenBandDspEngine(dir, sampleRateHz = 48_000).use { engine ->
            engine.ensureInitialized()
            assertTrue("Core 10-band MappedByteBuffer LUT must be ready", engine.isMappedReady)
            assertEquals(CoreTenBandDspEngine.EXPECTED_TABLE_BYTES, engine.mappedTableBytes)

            val flatProfile = DeviceProfile(
                bands = List(10) { 0.0f },
                preampDb = 0.0f,
                spatializerEnabled = false,
                msImagerEnabled = false,
                truePeakLimiterEnabled = true,
                limiterCeilingDb = -0.5f,
                subMonoCutoffHz = 140
            )
            val bassBoostProfile = flatProfile.copy(
                bands = listOf(0.0f, 8.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f) // +8 dB @ 63 Hz
            )

            // Warm up then verify O(1) MappedByteBuffer lookup latency
            engine.configureFromProfile(flatProfile)
            engine.configureFromProfile(bassBoostProfile)
            assertTrue(
                "MappedByteBuffer 10-band biquad lookup must be sub-2ms (was ${engine.lastLookupLatencyUs} us)",
                engine.lastLookupLatencyUs < 2000f
            )
            val boostedBand1 = engine.getActiveBandCoefficients(1)
            assertTrue(
                "Boosted 63 Hz b0 coefficient must exceed unity (was ${boostedBand1[0]})",
                boostedBand1[0] > 1.001f
            )

            // Generate 63 Hz stereo sine wave and compare flat vs +8 dB @ 63 Hz RMS
            val frames = 2048
            fun makeSine63Hz(amp: Float = 0.2f): FloatArray {
                val pcm = FloatArray(frames * 2)
                for (i in 0 until frames) {
                    val v = (amp * kotlin.math.sin(2.0 * Math.PI * 63.0 * i / 48_000.0)).toFloat()
                    pcm[i * 2] = v
                    pcm[i * 2 + 1] = v
                }
                return pcm
            }

            engine.resetFilterStates()
            engine.configureFromProfile(flatProfile)
            val flatPcm = makeSine63Hz()
            engine.processStereoInterleaved(flatPcm, frames)
            val flatRms = CoreTenBandDspEngine.measureRms(flatPcm)

            engine.resetFilterStates()
            engine.configureFromProfile(bassBoostProfile)
            val boostPcm = makeSine63Hz()
            engine.processStereoInterleaved(boostPcm, frames)
            val boostRms = CoreTenBandDspEngine.measureRms(boostPcm)
            assertTrue(
                "+8 dB @ 63 Hz peaking EQ must significantly boost 63 Hz sine RMS ($boostRms vs $flatRms)",
                boostRms > flatRms * 1.45f
            )

            // Verify <140 Hz phase-coherent mono sub-bass anchor collapses out-of-phase 50 Hz L/R
            engine.resetFilterStates()
            engine.configureFromProfile(flatProfile)
            val oppositePhaseSub = FloatArray(frames * 2)
            for (i in 0 until frames) {
                val s = (0.35f * kotlin.math.sin(2.0 * Math.PI * 50.0 * i / 48_000.0)).toFloat()
                oppositePhaseSub[i * 2] = s
                oppositePhaseSub[i * 2 + 1] = -s
            }
            engine.processStereoInterleaved(oppositePhaseSub, frames)
            val subOutRms = CoreTenBandDspEngine.measureRms(oppositePhaseSub)
            assertTrue(
                "Mono sub-bass anchor (<140 Hz) must attenuate out-of-phase 50 Hz L/R energy (rms=$subOutRms)",
                subOutRms < 0.12f
            )

            // Verify True-Peak Limiter & NaN/Infinity safety
            engine.resetFilterStates()
            engine.configureFromProfile(flatProfile.copy(limiterCeilingDb = -0.5f, truePeakLimiterEnabled = true))
            val overdrive = FloatArray(64) { if (it == 0) Float.NaN else if (it == 1) Float.POSITIVE_INFINITY else 3.5f }
            engine.processStereoInterleaved(overdrive, 32)
            for (sample in overdrive) {
                assertTrue("Output must always be finite", sample.isFinite())
                assertTrue("True-Peak limiter must keep samples <= 0.95 (was $sample)", kotlin.math.abs(sample) <= 0.95f)
            }

            // Verify 360° speaker map acoustic geometry & azimuth math
            assertEquals(0f, CoreTenBandDspEngine.computeAzimuthDegrees(0f, -0.4f), 0.1f)
            assertEquals(90f, CoreTenBandDspEngine.computeAzimuthDegrees(0.4f, 0f), 0.1f)
            assertEquals(-90f, CoreTenBandDspEngine.computeAzimuthDegrees(-0.4f, 0f), 0.1f)
            assertTrue(
                "Closer speaker must yield higher distance gain dB than distant speaker",
                CoreTenBandDspEngine.computeDistanceGainDb(0.20f) > CoreTenBandDspEngine.computeDistanceGainDb(0.60f)
            )
            val defaultPositions = SpeakerNode.defaultNormalizedPositions()
            val balancedGeo = CoreTenBandDspEngine.computeSpatialGeometry(defaultPositions, emptyList())
            assertTrue("Default 360° ring must be centered", kotlin.math.abs(balancedGeo.stageBalance) < 0.05f)
            assertTrue("Default 360° ring must span >= 270 deg", balancedGeo.azimuthSpreadDeg >= 270f)

            val rightHeavy = defaultPositions.toMutableMap().apply {
                put("L", SpeakerCoordinate(0.75f, 0.50f))
                put("FL", SpeakerCoordinate(0.78f, 0.25f))
            }
            val shiftedGeo = CoreTenBandDspEngine.computeSpatialGeometry(rightHeavy, listOf("MASTER", "L", "R", "FL", "FR"))
            assertTrue("Moving speakers right must shift stageBalance positive", shiftedGeo.stageBalance > 0.25f)
        }
    }

    @Test
    fun songIqEngine_flowSpeakerLayoutAndPerSectionAiIsolation() {
        val dir = tempFolder.newFolder("flow_section_banks")
        CentroidBankEngine(dir).use { bank ->
            val iq = SongIqEngine(bank)
            val baseProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
                subExciterAmount = 0.33f,
                multibandGlueAmount = 0.44f,
                limiterCeilingDb = -1.2f,
                masterDsp = MasterDspMode.CINEMA_SURROUND,
                betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                spatialWidth = 1.55f,
                stereoLayoutName = "Manual Reference Stage",
                customRoute = listOf("MASTER", "L", "R"),
                speakerPositions = mapOf(
                    "MASTER" to SpeakerCoordinate(0.50f, 0.50f),
                    "SUB" to SpeakerCoordinate(0.50f, 0.85f),
                    "FL" to SpeakerCoordinate(0.20f, 0.20f)
                )
            )
            val fft = floatArrayOf(1.6f, 1.5f, 0.9f, 1.0f, 0.9f, 1.0f, 1.1f)

            // 1. Direct FLOW speaker layout evaluation: symmetric SUB at x=0.50, bounded coordinates & gains
            val symDecision = iq.evaluateFlowSpeakerLayout(
                fft7 = fft,
                trackFlavor = "Symphonic 3D",
                effectiveTarget = AudioTarget.BLUETOOTH,
                spatialWidth = 1.32f,
                spatialDepth = 0.55f,
                vocalFocus = 0.72f,
                currentProfile = baseProfile,
                isMidShift = false
            )
            assertEquals(13, symDecision.speakerPositions.size)
            assertEquals(0.50f, symDecision.speakerPositions["MASTER"]!!.x, 0.001f)
            assertEquals(0.50f, symDecision.speakerPositions["MASTER"]!!.y, 0.001f)
            assertEquals(0.50f, symDecision.speakerPositions["SUB"]!!.x, 0.001f)
            assertEquals(0.50f, symDecision.speakerPositions["C"]!!.x, 0.001f)
            assertTrue(
                "Symmetric FL/FR X coordinates must mirror around 0.50",
                kotlin.math.abs((symDecision.speakerPositions["FL"]!!.x + symDecision.speakerPositions["FR"]!!.x) - 1.0f) < 0.01f
            )
            assertTrue(symDecision.speakerPositions.values.all { it.x in 0.08f..0.92f && it.y in 0.08f..0.92f })
            assertTrue(symDecision.speakerNodeGains.values.all { it in 0.4f..1.4f })
            assertTrue(symDecision.customRoute.contains("SL"))

            // Mid-shift smooth 30% blend keeps transitions gradual
            val midDecision = iq.evaluateFlowSpeakerLayout(
                fft7 = fft,
                trackFlavor = "Symphonic 3D",
                effectiveTarget = AudioTarget.BLUETOOTH,
                spatialWidth = 1.32f,
                spatialDepth = 0.55f,
                vocalFocus = 0.72f,
                currentProfile = baseProfile,
                isMidShift = true
            )
            val targetFlX = symDecision.speakerPositions["FL"]!!.x
            val expectedFlX = 0.70f * 0.20f + 0.30f * targetFlX
            assertEquals(expectedFlX, midDecision.speakerPositions["FL"]!!.x, 0.01f)

            // 2. Per-section AI toggles blocked -> preserve currentProfile values cleanly
            val track = MediaTrackInfo(title = "Acoustic Symphony", artist = "Orchestra", isPlaying = true)
            val blocked = iq.synthesizeForTrack(
                track = track,
                effectiveTarget = AudioTarget.BLUETOOTH,
                currentProfile = baseProfile,
                fft7 = fft,
                userOverrodeMaster = false,
                userOverrodeBeta = false,
                aiAllowsPresets = false,
                aiAllowsMaster = false,
                aiAllowsIndustryRack = false,
                aiAllowsBeta = false,
                aiAllowsSpatial = false,
                aiAllowsFlowMap = false
            )
            assertNull("aiAllowsPresets=false must skip preset matching", blocked.matchedPresetTitle)
            assertEquals(MasterDspMode.CINEMA_SURROUND, blocked.masterDsp)
            assertEquals(BetaDspMode.ANALOG_TUBE_WARMTH, blocked.betaDsp)
            assertEquals(0.33f, blocked.subExciterAmt, 0.001f)
            assertEquals(0.44f, blocked.multibandGlueAmt, 0.001f)
            assertEquals(-1.2f, blocked.limiterCeilingDb, 0.001f)
            assertEquals(1.55f, blocked.spatialWidth, 0.001f)
            assertEquals("Manual Reference Stage", blocked.stereoLayoutName)
            assertEquals(baseProfile.customRoute, blocked.customRoute)
            assertEquals(baseProfile.speakerPositions, blocked.speakerPositions)
        }
    }

    @Test
    fun fourStageAcousticPipeline_antiStacking_binauralVsXtc_all13FlowNodes_andRealPresetMatching() {
        val dir = tempFolder.newFolder("four_stage_banks")
        CentroidBankEngine(dir).use { bank ->
            val iq = SongIqEngine(bank)

            // 1. Stage 2 Anti-Stacking Harmonic & Dynamics Balancer
            val stacked = iq.balanceHarmonicAndDynamics(
                rawExciter = 0.95f,
                rawGlue = 0.92f,
                rawPunch = 0.88f,
                masterDsp = MasterDspMode.CLUB_PUNCH,
                trackFlavor = "Sub-Bass Punch",
                effectiveTarget = AudioTarget.BLUETOOTH,
                vocalEnergy = 0.8f,
                bassEnergy = 1.5f,
                crestRatio = 1.1f
            )
            assertTrue(stacked.subExciterEnabled)
            assertTrue(stacked.multibandGlueEnabled)
            assertTrue(stacked.truePeakLimiterEnabled)
            assertTrue(
                "Anti-stacking budget must keep Exciter + Glue + Punch <= 1.48f (was ${stacked.subExciterAmt + stacked.multibandGlueAmt + stacked.transientPunchAmt})",
                (stacked.subExciterAmt + stacked.multibandGlueAmt + stacked.transientPunchAmt) <= 1.49f
            )
            assertTrue(stacked.preampDb in -2.0f..0.0f)

            val refBypass = iq.balanceHarmonicAndDynamics(
                rawExciter = 0.50f,
                rawGlue = 0.50f,
                rawPunch = 0.40f,
                masterDsp = MasterDspMode.REFERENCE_LINEAR,
                trackFlavor = "Crystal Acoustic",
                effectiveTarget = AudioTarget.WIRED_USB,
                vocalEnergy = 1.1f,
                bassEnergy = 0.80f,
                crestRatio = 1.65f
            )
            assertFalse("Reference Linear + high bass/crest disables sub exciter", refBypass.subExciterEnabled)
            assertFalse("Reference Linear + high crest disables multiband glue", refBypass.multibandGlueEnabled)
            assertFalse("Reference Linear + wired high crest disables limiter", refBypass.truePeakLimiterEnabled)

            // 2. Stage 3 Spatial Judge: Active Binaural HRTF vs Speaker XTC Wide switching & L/R micro-balance
            val synthStereoMatch = bank.searchStereoPreLayoutBank(floatArrayOf(1f, 1f, 1f, 1f, 1f, 1f, 1f), AudioTarget.BLUETOOTH.devCode)
            val fpsSpatial = iq.evaluateSpatialAndStereoJudge(
                fft7 = floatArrayOf(0.8f, 0.9f, 1.0f, 1.1f, 1.2f, 1.3f, 1.4f),
                trackFlavor = "FPS Esports",
                effectiveTarget = AudioTarget.BLUETOOTH,
                stereoMatch = synthStereoMatch,
                trackTitle = "Valorant Footsteps Competitive"
            )
            assertEquals(SpatialRenderMode.BINAURAL, fpsSpatial.spatialMode)
            assertTrue("AI L/R micro-balance must stay in -0.06..+0.06", fpsSpatial.lrMicroBalance in -0.06f..0.06f)

            val arenaSpatial = iq.evaluateSpatialAndStereoJudge(
                fft7 = floatArrayOf(1.2f, 1.2f, 1.0f, 1.1f, 0.9f, 1.0f, 1.0f),
                trackFlavor = "Symphonic 3D",
                effectiveTarget = AudioTarget.BLUETOOTH,
                stereoMatch = synthStereoMatch,
                trackTitle = "Symphonic Orchestra Concert Hall Arena"
            )
            assertEquals(SpatialRenderMode.HYBRID_HRTF_XTC, arenaSpatial.spatialMode)

            val xtcSpatial = iq.evaluateSpatialAndStereoJudge(
                fft7 = floatArrayOf(1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 0.9f),
                trackFlavor = "Warm Groove",
                effectiveTarget = AudioTarget.BLUETOOTH,
                stereoMatch = synthStereoMatch,
                trackTitle = "Nearfield Soundbar Speaker Live"
            )
            assertEquals(SpatialRenderMode.CROSSTALK_CANCEL, xtcSpatial.spatialMode)

            // 3. All 13 [FLOW] nodes unlocked & per-node lock respected
            val baseProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
                speakerPositions = SpeakerNode.defaultNormalizedPositions().toMutableMap().apply {
                    put("SL", SpeakerCoordinate(0.11f, 0.44f))
                }
            )
            val flowAll13 = iq.evaluateFlowSpeakerLayout(
                fft7 = floatArrayOf(1.5f, 1.4f, 0.9f, 1.2f, 1.1f, 1.2f, 1.3f),
                trackFlavor = "Symphonic 3D",
                effectiveTarget = AudioTarget.BLUETOOTH,
                spatialWidth = 1.34f,
                spatialDepth = 0.56f,
                vocalFocus = 0.78f,
                currentProfile = baseProfile,
                isMidShift = false,
                lockedNodes = setOf("SL")
            )
            assertEquals(13, flowAll13.customRoute.size)
            assertTrue(flowAll13.customRoute.containsAll(listOf("MASTER", "C", "FL", "FR", "LR", "RL", "L", "R", "SL", "SR", "BL", "BR", "SUB")))
            assertEquals(0.11f, flowAll13.speakerPositions["SL"]!!.x, 0.001f)
            assertEquals(0.44f, flowAll13.speakerPositions["SL"]!!.y, 0.001f)

            // 4. Industry & User Preset matching picks genuine winning preset (never "Smart Auto-Routing")
            val esportsRes = iq.synthesizeForTrack(
                track = MediaTrackInfo(title = "Competitive FPS Footsteps", artist = "Arena", isPlaying = true),
                effectiveTarget = AudioTarget.BLUETOOTH,
                currentProfile = baseProfile,
                userOverrodeMaster = false,
                userOverrodeBeta = false
            )
            assertNotNull(esportsRes.matchedPresetTitle)
            assertTrue(esportsRes.matchedPresetTitle != "Smart Auto-Routing")
            assertEquals("FPS Esports Spatial", esportsRes.matchedPresetTitle)

            val customFft = floatArrayOf(1.6f, 1.5f, 1.1f, 0.9f, 0.9f, 1.1f, 1.2f)
            val customUserPreset = StudioPreset(
                id = "user_custom_fit",
                title = "Exact User Club Curve",
                subtitle = "User tailored contour",
                category = "User",
                bands = listOf(4.2f, 3.8f, 1.8f, 0.2f, -0.4f, 0.8f, 1.6f, 1.2f, 0.9f, 1.5f),
                preampDb = -1.2f,
                masterDsp = MasterDspMode.CLUB_PUNCH,
                betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                isUserPreset = true
            )
            val userMatched = iq.synthesizeForTrack(
                track = MediaTrackInfo(title = "Club Bass Drop", artist = "DJ Exact", isPlaying = true),
                effectiveTarget = AudioTarget.BLUETOOTH,
                currentProfile = baseProfile,
                fft7 = customFft,
                userOverrodeMaster = false,
                userOverrodeBeta = false,
                userPresets = listOf(customUserPreset)
            )
            assertNotNull(userMatched.matchedPresetTitle)
            assertTrue(userMatched.matchedPresetTitle != "Smart Auto-Routing")

            // 5. Speed-scaled interpolation alphas
            assertTrue(
                iq.interpolationAlphaFor(MidShiftSensitivity.FAST) > iq.interpolationAlphaFor(MidShiftSensitivity.NORMAL) &&
                    iq.interpolationAlphaFor(MidShiftSensitivity.NORMAL) > iq.interpolationAlphaFor(MidShiftSensitivity.SLOW)
            )
        }
    }

    @Test
    fun deviceAcousticManifold100M_mapsSub3MbFile_autoMatchesBrandsAndCategories_andSearchesUnder20ms() {
        val dir = tempFolder.newFolder("manifold_100m")
        DeviceAcousticManifold100M(dir).use { manifold ->
            manifold.ensureInitialized()
            assertTrue("100M manifold must initialize cleanly", manifold.isReady)

            val bankFile = File(dir, DeviceAcousticManifold100M.BANK_FILENAME)
            assertTrue("Bank file must exist", bankFile.exists())
            assertTrue(
                "100M bank file must stay < 3 MB (was ${bankFile.length()} bytes)",
                bankFile.length() < 3L * 1024L * 1024L
            )
            val totalAddressableStates = DeviceAcousticManifold100M.NUM_SEEDS.toLong() *
                DeviceAcousticManifold100M.ROWS_PER_SEED.toLong() *
                DeviceAcousticManifold100M.SUB_STATES_PER_BASIS.toLong()
            assertTrue(
                "100M coordinate space must cover >= 100,000,000 states (was $totalAddressableStates)",
                totalAddressableStates >= DeviceAcousticManifold100M.MANIFOLD_STATE_COUNT
            )

            // Auto-match across brands and listening categories
            val partyMatch = manifold.matchOnConnect(
                productName = "JBL PartyBox 310",
                outputKind = ConnectedOutputKind.BLUETOOTH_SPEAKER
            )
            assertEquals(DeviceCategory100M.PARTY_SPEAKER, partyMatch.category)
            assertEquals(SpatialRenderMode.CROSSTALK_CANCEL, partyMatch.spatialMode)
            assertEquals(-0.5f, partyMatch.limiterCeilingDb, 0.05f)

            val twsMatch = manifold.matchOnConnect(
                productName = "boAt Airdopes 141",
                outputKind = ConnectedOutputKind.BLUETOOTH_HEADPHONES
            )
            assertEquals(DeviceCategory100M.TWS_EARBUDS, twsMatch.category)
            assertEquals(SpatialRenderMode.BINAURAL, twsMatch.spatialMode)

            val carMatch = manifold.matchOnConnect(
                productName = "Car BT Audio",
                outputKind = ConnectedOutputKind.BLUETOOTH_SPEAKER
            )
            assertEquals(DeviceCategory100M.CAR_AUDIO, carMatch.category)

            val busMatch = manifold.matchOnConnect(
                productName = "Bus PA System",
                outputKind = ConnectedOutputKind.BLUETOOTH_SPEAKER
            )
            assertEquals(DeviceCategory100M.BUS_PA_SYSTEM, busMatch.category)

            val phoneMatch = manifold.matchOnConnect(
                productName = "Phone Internal Speaker",
                outputKind = ConnectedOutputKind.PHONE_SPEAKER
            )
            assertEquals(DeviceCategory100M.PHONE_SPEAKER, phoneMatch.category)

            val allAutoMatches = listOf(partyMatch, twsMatch, carMatch, busMatch, phoneMatch)
            assertEquals(
                "All 5 device types must produce distinct 10-band profiles",
                5,
                allAutoMatches.map { it.bands }.toSet().size
            )
            assertTrue(
                "All auto-matched preamps must stay strictly clamped -2.0..0.0 dB",
                allAutoMatches.all { it.preampDb in -2.0f..0.0f }
            )

            // Search across all 7 categories and verify < 20 ms search latency & <= 20 bounded results
            val queries = listOf("AirPods", "IEM", "Phone", "PartyBox", "Car", "Bus", "Soundbar")
            val observedCategories = mutableSetOf<DeviceCategory100M>()
            // Warm up once before timing checks
            manifold.search("AirPods")
            for (q in queries) {
                val results = manifold.search(q)
                assertTrue("Query '$q' must return 1..20 matches (got ${results.size})", results.size in 1..20)
                assertTrue(
                    "Query '$q' must finish under 20 ms (was ${results.first().searchTimeMs} ms)",
                    results.first().searchTimeMs < 20.0f
                )
                results.forEach { observedCategories.add(it.category) }
            }
            assertEquals(
                "Queries must cover all 7 DeviceCategory100M categories",
                DeviceCategory100M.entries.toSet(),
                observedCategories
            )
        }
    }

    @Test
    fun master360ProximityAndRealSpatialDspRouting_computesAsymmetricWeights_andDrivesDsp() {
        val defaultCoords = SpeakerNode.defaultNormalizedPositions()
        val basePcts = mapOf(
            "MASTER" to 100,
            "C" to 80, "FL" to 78, "FR" to 78, "LR" to 70, "RL" to 70,
            "L" to 62, "R" to 62, "SL" to 58, "SR" to 58,
            "BL" to 48, "BR" to 48, "SUB" to 72
        )
        val profile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            spatialWidth = 1.35f,
            lrBalance = 0f,
            speakerPositions = defaultCoords,
            speakerNodePercentages = basePcts
        )

        // 1. Center position returns exact base percentages
        val atCenter = Master360MotionEngine.computeLiveProximityPercentages(profile, 0.50f, 0.50f)
        assertEquals(80, atCenter["C"])
        assertEquals(62, atCenter["L"])
        assertEquals(62, atCenter["R"])

        // 2. Moving MASTER near R / SR raises right-side nodes well above left-side nodes (breaking mirror symmetry)
        val rCoord = defaultCoords["R"]!!
        val atRight = Master360MotionEngine.computeLiveProximityPercentages(
            profile = profile,
            masterX = rCoord.x,
            masterY = rCoord.y
        )
        assertTrue("R (${atRight["R"]}) must beat L (${atRight["L"]}) by >25%", atRight["R"]!! - atRight["L"]!! > 25)
        assertTrue("SR (${atRight["SR"]}) must beat SL (${atRight["SL"]})", atRight["SR"]!! - atRight["SL"]!! > 25)
        assertTrue("FR (${atRight["FR"]}) must beat FL (${atRight["FL"]})", atRight["FR"]!! - atRight["FL"]!! > 20)
        assertTrue("RL (${atRight["RL"]}) must beat LR (${atRight["LR"]})", atRight["RL"]!! - atRight["LR"]!! > 20)
        assertTrue("BR (${atRight["BR"]}) must beat BL (${atRight["BL"]})", atRight["BR"]!! - atRight["BL"]!! > 20)
        assertTrue("Closest R node must boost >= 90%", atRight["R"]!! >= 90)

        // Muted 0% nodes remain 0%, and locked nodes stay within ±10% of base pinned value
        val mutedAndLockedProfile = profile.copy(
            speakerNodePercentages = basePcts.toMutableMap().apply {
                put("SL", 0)
            }
        )
        val atRightWithLock = Master360MotionEngine.computeLiveProximityPercentages(
            profile = mutedAndLockedProfile,
            masterX = rCoord.x,
            masterY = rCoord.y,
            lockedNodes = setOf("L")
        )
        assertEquals("Muted SL (0%) must remain 0% even during movement", 0, atRightWithLock["SL"])
        assertTrue(
            "Locked L node (${atRightWithLock["L"]}) must stay near pinned 62% (±10%)",
            atRightWithLock["L"]!! in 52..72
        )

        // 3. Moving MASTER near C vs near SUB swaps front-center vs sub-bass weights dynamically
        val cCoord = defaultCoords["C"]!!
        val atFrontCenter = Master360MotionEngine.computeLiveProximityPercentages(profile, cCoord.x, cCoord.y)
        assertTrue("Near C: C (${atFrontCenter["C"]}) must exceed 90%", atFrontCenter["C"]!! > 90)
        assertTrue("Near C: BL (${atFrontCenter["BL"]}) must attenuate <= 35%", atFrontCenter["BL"]!! <= 35)
        assertTrue("Near C: BR (${atFrontCenter["BR"]}) must attenuate <= 35%", atFrontCenter["BR"]!! <= 35)
        assertTrue("Near C: SUB (${atFrontCenter["SUB"]}) must attenuate <= 38%", atFrontCenter["SUB"]!! <= 38)

        val subCoord = defaultCoords["SUB"]!!
        val atSub = Master360MotionEngine.computeLiveProximityPercentages(profile, subCoord.x, subCoord.y)
        assertTrue("Near SUB: SUB (${atSub["SUB"]}) must exceed 85%", atSub["SUB"]!! > 85)
        assertTrue("Near SUB: C (${atSub["C"]}) must drop <= 35%", atSub["C"]!! <= 35)

        // 4. HardwareDspController real spatial DSP routing (non-zero directional deltas & safe unattached execution)
        val dsp = HardwareDspController()
        dsp.applyMaster360Position(rCoord.x, rCoord.y, profile, AudioTarget.BLUETOOTH, bypass = false, clippingGuard = true)
        val rightLrDelta = dsp.lastAppliedFlowLrDelta
        assertTrue("Right MASTER must push positive flowLrDelta (was $rightLrDelta)", rightLrDelta > 0.25f)

        val lCoord = defaultCoords["L"]!!
        dsp.applyMaster360Position(lCoord.x, lCoord.y, profile, AudioTarget.BLUETOOTH, bypass = false, clippingGuard = true)
        val leftLrDelta = dsp.lastAppliedFlowLrDelta
        assertTrue("Left MASTER must push negative flowLrDelta (was $leftLrDelta)", leftLrDelta < -0.25f)

        dsp.applyMaster360Position(cCoord.x, cCoord.y, profile, AudioTarget.BLUETOOTH, bypass = false, clippingGuard = true)
        val frontBiasAtC = dsp.lastAppliedFrontRearBias
        val subWeightAtC = dsp.lastAppliedSubWeight
        val preEqAtC = dsp.buildEffectivePreEqBands(profile, AudioTarget.BLUETOOTH, masterX = cCoord.x, masterY = cCoord.y)
        val postAtC = dsp.computePostEqContour(profile, AudioTarget.BLUETOOTH)

        dsp.applyMaster360Position(subCoord.x, subCoord.y, profile, AudioTarget.BLUETOOTH, bypass = false, clippingGuard = true)
        val frontBiasAtSub = dsp.lastAppliedFrontRearBias
        val subWeightAtSub = dsp.lastAppliedSubWeight
        val preEqAtSub = dsp.buildEffectivePreEqBands(profile, AudioTarget.BLUETOOTH, masterX = subCoord.x, masterY = subCoord.y)
        val postAtSub = dsp.computePostEqContour(profile, AudioTarget.BLUETOOTH)

        assertTrue("Front C bias ($frontBiasAtC) > Rear SUB bias ($frontBiasAtSub)", frontBiasAtC > frontBiasAtSub + 0.35f)
        assertTrue("Sub weight near SUB ($subWeightAtSub) > near C ($subWeightAtC)", subWeightAtSub > subWeightAtC + 0.35f)
        assertTrue(
            "Pre-EQ 62 Hz band must increase near SUB (${preEqAtSub[1].second}) vs near C (${preEqAtC[1].second})",
            preEqAtSub[1].second > preEqAtC[1].second + 0.8f
        )
        assertTrue(
            "Post-EQ 60 Hz band must increase near SUB (${postAtSub[0]}) vs near C (${postAtC[0]})",
            postAtSub[0] > postAtC[0] + 0.4f
        )
        assertTrue(
            "Post-EQ air band (14 kHz) must be brighter near Front C (${postAtC[5]}) vs Rear SUB (${postAtSub[5]})",
            postAtC[5] > postAtSub[5] + 0.3f
        )

        // Dolby Atmos Synergy preserves strict caps even under extreme spatial weights
        val dolbyShaped = dsp.shapeProfileForDolbySynergy(
            profile.copy(bands = List(10) { 6.0f }, spatialWidth = 1.9f, spatialRoomSize = 0.8f),
            synergyActive = true
        )
        assertTrue(dolbyShaped.bands.all { it in -3.5f..3.5f })
        assertTrue(dolbyShaped.spatialWidth <= 1.08f)

        // CoreTenBandDspEngine geometry reflects right-shifted MASTER cleanly
        val rightGeo = CoreTenBandDspEngine.computeSpatialGeometry(
            positions = defaultCoords,
            customRoute = emptyList(),
            nodePercentages = basePcts,
            masterOverride = rCoord
        )
        assertTrue("Right MASTER must shift live stageBalance positive (was ${rightGeo.stageBalance})", rightGeo.stageBalance > 0.15f)
    }

    @Test
    fun bugBountyFixes_peqPartialLockAscending_dolbyLoudnessMatch_andBoundedApoReader() {
        // 1. Partial PEQ manual locks never invert adjacent frequencies while preserving locked anchors
        val currentPeq = listOf(
            PeqBand(32, 2.0f, 0.71f, PeqFilterType.LOW_SHELF, true),
            PeqBand(120, 4.5f, 1.41f, PeqFilterType.PEAK, true), // Locked at 120 Hz
            PeqBand(250, 1.0f, 1.41f, PeqFilterType.PEAK, true),
            PeqBand(500, -1.5f, 1.80f, PeqFilterType.PEAK, true), // Locked at 500 Hz
            PeqBand(1000, 0.5f, 1.41f, PeqFilterType.PEAK, true)
        )
        // AI proposes unlocked band 0 above locked band 1 (180 > 120) and unlocked band 2 above locked band 3 (900 > 500)
        val aiPeq = listOf(
            PeqBand(180, 3.0f, 0.71f, PeqFilterType.LOW_SHELF, true),
            PeqBand(300, 2.0f, 1.41f, PeqFilterType.PEAK, true),
            PeqBand(900, -2.5f, 1.60f, PeqFilterType.PEAK, true),
            PeqBand(1200, 1.5f, 1.41f, PeqFilterType.PEAK, true),
            PeqBand(2400, 2.2f, 1.41f, PeqFilterType.PEAK, true)
        )
        val merged = EqBandHelper.mergeAiPeqWithLocks(
            currentPeq = currentPeq,
            aiPeq = aiPeq,
            lockedIndices = setOf(1, 3),
            dolbySynergyActive = false
        )
        assertEquals("Locked B2 frequency must remain untouched at 120 Hz", 120, merged[1].centerHz)
        assertEquals("Locked B2 gain must remain untouched at 4.5 dB", 4.5f, merged[1].gainDb, 0.01f)
        assertEquals("Locked B4 frequency must remain untouched at 500 Hz", 500, merged[3].centerHz)
        assertEquals("Locked B4 gain must remain untouched at -1.5 dB", -1.5f, merged[3].gainDb, 0.01f)
        for (i in 1 until merged.size) {
            assertTrue(
                "PEQ frequencies must remain strictly ascending under partial locks: B$i (${merged[i - 1].centerHz}) < B${i + 1} (${merged[i].centerHz})",
                merged[i - 1].centerHz < merged[i].centerHz
            )
        }

        // 2. HardwareDspController propagates isDolbySynergyActive into buildEffectivePreEqBands & computePostEqContour
        val dsp = HardwareDspController()
        val hotProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            bands = List(10) { 6.0f },
            subExciterEnabled = true,
            subExciterAmount = 0.8f
        )
        dsp.simulatedDolbyAtmosOverride = false
        val normalPre = dsp.buildEffectivePreEqBands(hotProfile, AudioTarget.BLUETOOTH)
        val normalPost = dsp.computePostEqContour(hotProfile, AudioTarget.BLUETOOTH)

        dsp.simulatedDolbyAtmosOverride = true
        val dolbyPre = dsp.buildEffectivePreEqBands(hotProfile, AudioTarget.BLUETOOTH)
        val dolbyPost = dsp.computePostEqContour(hotProfile, AudioTarget.BLUETOOTH)
        dsp.simulatedDolbyAtmosOverride = null

        assertTrue("Dolby Atmos Synergy must clamp Pre-EQ bands to <= 3.5 dB", dolbyPre.all { it.second in -3.5f..3.5f })
        assertTrue("Normal Pre-EQ bands exceed 3.5 dB on +6 dB profile", normalPre.any { it.second > 3.5f })
        assertTrue("Dolby Atmos Synergy scales down Post-EQ sub contour", dolbyPost[0] < normalPost[0])

        // 3. readBoundedUtf8Text reads valid APO files and rejects oversized > 512 KB payloads
        val validApo = "Preamp: -1.5 dB\nFilter 1: ON PK Fc 100 Hz Gain 2.5 dB Q 1.41\n"
        val loadedValid = readBoundedUtf8Text(ByteArrayInputStream(validApo.toByteArray(Charsets.UTF_8)), 1024)
        assertEquals(validApo, loadedValid)

        val oversizedBytes = ByteArray(2048) { 'A'.code.toByte() }
        val loadedOversized = readBoundedUtf8Text(ByteArrayInputStream(oversizedBytes), 1024)
        assertNull("Streams exceeding maxBytes must return null immediately", loadedOversized)
    }
}


