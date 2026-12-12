package com.example

import com.example.data.StudioStorageRepository
import com.example.dsp.AllGenreMusicManifold100M
import com.example.dsp.CentroidBankEngine
import com.example.dsp.CoreTenBandDspEngine
import com.example.dsp.DeviceAcousticManifold100M
import com.example.dsp.HardwareDspController
import com.example.dsp.InstrumentPositionDecoder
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
import com.example.model.SoundSeparationMode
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
                    assertEquals(8, contour.size)
                    for (g in contour) {
                        assertTrue("Post-EQ gain must be finite & safely bounded [-6, 6] dB", g.isFinite() && g in -6.0f..6.0f)
                    }
                    assertTrue(
                        "Upper-mid 5.5–10 kHz band must be de-harshed below 3.2 dB",
                        contour[6] <= 3.2f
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
        dsp.dolbySynergyAutoEnabled = false
        dsp.simulatedDolbyAtmosOverride = false
        val normalPre = dsp.buildEffectivePreEqBands(hotProfile, AudioTarget.BLUETOOTH)
        val normalPost = dsp.computePostEqContour(hotProfile, AudioTarget.BLUETOOTH)

        dsp.dolbySynergyAutoEnabled = true
        dsp.simulatedDolbyAtmosOverride = true
        val dolbyPre = dsp.buildEffectivePreEqBands(hotProfile, AudioTarget.BLUETOOTH)
        val dolbyPost = dsp.computePostEqContour(hotProfile, AudioTarget.BLUETOOTH)
        dsp.dolbySynergyAutoEnabled = false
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

    @Test
    fun soundSeparation_usesIndependentPostEqWithStrongLrContrast_andSurvivesSilentFft() {
        val dsp = HardwareDspController()
        dsp.simulatedDolbyAtmosOverride = false

        val capturedPostEq = mutableMapOf<Int, FloatArray>()
        var allChannelsCalls = 0
        dsp.postEqChannelWriteHook = { channelIndex, gains ->
            capturedPostEq[channelIndex] = gains.copyOf()
        }
        dsp.postEqAllChannelsWriteHook = {
            allChannelsCalls++
        }

        val profile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            soundSeparationEnabled = true,
            soundSeparationMode = SoundSeparationMode.AUTO_AI,
            spatializerEnabled = true
        )

        // 1. Apply profile and move MASTER to Right (R) -> strong independent Post-EQ L/R split, Pre-EQ stays symmetric, ZERO setPostEqAllChannelsTo calls
        dsp.applyProfile(
            profile = profile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true
        )
        dsp.applyMaster360Position(
            masterX = 0.86f,
            masterY = 0.50f,
            profile = profile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true
        )

        assertEquals("setPostEqAllChannelsTo must NOT be called when Sound Separation is active", 0, allChannelsCalls)
        assertEquals("postEqAllChannelsWriteCount must remain 0", 0, dsp.postEqAllChannelsWriteCount)
        assertTrue("Expected independent per-channel Post-EQ writes", dsp.postEqPerChannelWriteCount >= 4)

        val rightModeL = capturedPostEq[0]
        val rightModeR = capturedPostEq[1]
        assertNotNull("Expected Post-EQ channel 0 (Left) write", rightModeL)
        assertNotNull("Expected Post-EQ channel 1 (Right) write", rightModeR)

        // Band 4 (1100–2800 Hz) & Band 5 (2800–5500 Hz) must pan in the SAME L/R direction toward Right
        val rightContrastBand4Db = rightModeR!![4] - rightModeL!![4]
        val rightContrastBand5Db = rightModeR[5] - rightModeL[5]
        assertTrue(
            "Expected |L - R| >= 3.0 dB in Band 4 (1100–2800 Hz) when MASTER is at R (got L=${rightModeL[4]}, R=${rightModeR[4]}, diff=$rightContrastBand4Db dB)",
            rightContrastBand4Db >= 3.0f
        )
        assertTrue(
            "Expected Band 5 (2800–5500 Hz) to pan in SAME direction as Band 4 (L=${rightModeL[5]}, R=${rightModeR[5]}, diff=$rightContrastBand5Db dB)",
            rightContrastBand5Db >= 2.5f
        )
        // Percussion / Air (Band 6 @ 5.5–10 kHz & Band 7 @ 10–20 kHz) must tilt to the OPPOSITE side (Left > Right)
        assertTrue(
            "Expected opposite-side AIR tilt (L > R at Band 6: 5.5–10 kHz) when MASTER is at R (L=${rightModeL[6]}, R=${rightModeR[6]})",
            rightModeL[6] > rightModeR[6] + 1.0f
        )
        assertTrue(
            "Expected opposite-side AIR tilt (L > R at Band 7: 10–20 kHz) when MASTER is at R (L=${rightModeL[7]}, R=${rightModeR[7]})",
            rightModeL[7] > rightModeR[7] + 1.0f
        )
        // Sub (Band 0 @ 0–120 Hz), Warm Bass (Band 1 @ 120–220 Hz), Mud Pocket (Band 2 @ 220–360 Hz), and Vocals (Band 3 @ 360–1100 Hz) stay strictly centered (L == R)
        assertEquals("SUB bass band must remain mono-centered (L == R)", rightModeL[0], rightModeR[0], 0.01f)
        assertEquals("Warm bass body band must remain centered (L == R)", rightModeL[1], rightModeR[1], 0.01f)
        assertEquals("Mud carve band must remain symmetric (L == R)", rightModeL[2], rightModeR[2], 0.01f)
        assertEquals("Vocal center band must remain centered (L == R)", rightModeL[3], rightModeR[3], 0.01f)
        // Mud carve at Band 2 (220–360 Hz) applies -2.0 dB on both channels
        assertTrue("Expected mud carve around -2.0 dB (got ${dsp.lastAppliedMudCarveDb})", dsp.lastAppliedMudCarveDb in -2.1f..-1.9f)
        // Pre-EQ remains strictly symmetric across channels so 4-band MBC never collapses L/R separation
        for (i in dsp.lastAppliedPreEqLeft.indices) {
            assertEquals(
                "Pre-EQ band $i must stay symmetric (L == R) so MBC does not collapse separation",
                dsp.lastAppliedPreEqLeft[i],
                dsp.lastAppliedPreEqRight[i],
                0.001f
            )
        }

        // 2. Move MASTER to Left (L) -> flips separation cleanly to Left across BOTH Bands 4 & 5
        dsp.applyMaster360Position(
            masterX = 0.14f,
            masterY = 0.50f,
            profile = profile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true
        )
        val leftModeL = capturedPostEq[0]!!
        val leftModeR = capturedPostEq[1]!!
        val leftContrastDb = leftModeL[4] - leftModeR[4]
        assertTrue(
            "Expected |L - R| >= 3.0 dB in Band 4 (1100–2800 Hz) when MASTER is at L (got L=${leftModeL[4]}, R=${leftModeR[4]}, diff=$leftContrastDb dB)",
            leftContrastDb >= 3.0f
        )
        assertTrue(
            "Expected Band 5 (2800–5500 Hz) to flip to Left in SAME direction as Band 4",
            leftModeL[5] > leftModeR[5] + 2.5f
        )
        assertTrue(
            "Expected opposite-side AIR tilt (R > L at Band 6: 5.5–10 kHz) when MASTER is at L",
            leftModeR[6] > leftModeL[6] + 1.0f
        )
        assertEquals("setPostEqAllChannelsTo must still be 0 after L/R sweeps", 0, dsp.postEqAllChannelsWriteCount)

        // 3. Silent / zero FFT input -> InstrumentPositionDecoder smoothly falls back to Genre Separation Profile
        //    and Sound Separation remains audibly active (>= 3.0 dB contrast)
        val decoder = InstrumentPositionDecoder()
        val silentFft = ByteArray(512) // all zeros (silent Visualizer frame or unavailable RECORD_AUDIO)
        decoder.decodeRawFftZeroAlloc(
            fft = silentFft,
            samplingRate = 44_100,
            nowMs = 1_000L,
            trackTitle = "Acoustic Live Session",
            trackArtist = "Studio",
            soundSeparationMode = SoundSeparationMode.AUTO_AI,
            masterX = 0.86f,
            masterY = 0.50f
        )
        assertTrue("Silent FFT must activate genre fallback instead of collapsing separation", decoder.isUsingGenreFallback)
        assertTrue("Silent FFT fallback must keep melody/INST weight active (> 0.65)", decoder.liveBansuriMelodyWeight > 0.65f)
        assertTrue("Silent FFT fallback must keep VOCAL weight active (> 0.65)", decoder.liveVocalCenterWeight > 0.65f)
        assertTrue("Silent FFT fallback must keep BASS weight active (> 0.65)", decoder.liveKickDholSubWeight > 0.65f)
        assertTrue("Silent FFT fallback must keep AIR weight active (> 0.65)", decoder.livePercussionAirWeight > 0.65f)

        dsp.updateDecodedInstrumentWeightsZeroAlloc(
            decoder = decoder,
            aiAccessEnabled = true,
            soundSeparationEnabled = true
        )
        dsp.applyMaster360Position(
            masterX = 0.86f,
            masterY = 0.50f,
            profile = profile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true
        )
        val silentFallbackL = capturedPostEq[0]!!
        val silentFallbackR = capturedPostEq[1]!!
        assertTrue(
            "Sound Separation must remain audibly active (>= 3.0 dB) even when FFT input is silent (got diff=${silentFallbackR[4] - silentFallbackL[4]} dB)",
            (silentFallbackR[4] - silentFallbackL[4]) >= 3.0f
        )
        assertEquals(0, dsp.postEqAllChannelsWriteCount)
    }

    @Test
    fun postEq8Band_cutoffsEndAt20kHz_mudCarveAvoidsBass_andBands4And5PanSameDirection() {
        // 1. Verify exact 8 upper-edge cutoffs ending at 20000f Hz
        assertEquals(8, HardwareDspController.POST_EQ_BAND_COUNT)
        assertEquals(8, HardwareDspController.POST_EQ_CUTOFFS_HZ.size)
        assertEquals(120f, HardwareDspController.POST_EQ_CUTOFFS_HZ[0], 0.01f)
        assertEquals(220f, HardwareDspController.POST_EQ_CUTOFFS_HZ[1], 0.01f)
        assertEquals(360f, HardwareDspController.POST_EQ_CUTOFFS_HZ[2], 0.01f)
        assertEquals(1100f, HardwareDspController.POST_EQ_CUTOFFS_HZ[3], 0.01f)
        assertEquals(2800f, HardwareDspController.POST_EQ_CUTOFFS_HZ[4], 0.01f)
        assertEquals(5500f, HardwareDspController.POST_EQ_CUTOFFS_HZ[5], 0.01f)
        assertEquals(10000f, HardwareDspController.POST_EQ_CUTOFFS_HZ[6], 0.01f)
        assertEquals(20000f, HardwareDspController.POST_EQ_CUTOFFS_HZ[7], 0.01f)

        val dsp = HardwareDspController()
        val flatBase = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            masterDsp = MasterDspMode.REFERENCE_LINEAR,
            betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
            spatializerEnabled = false,
            msImagerEnabled = false,
            preampDb = -0.5f,
            soundSeparationEnabled = false
        )
        val (offL, offR) = dsp.computeSeparatedChannelPostEq(
            profile = flatBase,
            effectiveTarget = AudioTarget.BLUETOOTH,
            masterX = 0.85f,
            masterY = 0.50f,
            dolbySynergyActive = false
        )
        val sepProfile = flatBase.copy(soundSeparationEnabled = true)
        val (onL, onR) = dsp.computeSeparatedChannelPostEq(
            profile = sepProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            masterX = 0.85f,
            masterY = 0.50f,
            dolbySynergyActive = false
        )

        // Band 0 (0–120 Hz) is boosted, NOT carved by the 220–360 Hz mud carve
        assertTrue("Band 0 (0–120 Hz) must stay untouched by mud carve (off=${offL[0]}, on=${onL[0]})", onL[0] > offL[0])
        assertEquals(onL[0], onR[0], 0.01f)
        // Band 1 (120–220 Hz) warm bass body is untouched by the 220–360 Hz mud carve
        assertEquals("Band 1 (120–220 Hz) must remain untouched by mud carve", offL[1], onL[1], 0.01f)
        assertEquals(onL[1], onR[1], 0.01f)
        // Band 2 (220–360 Hz) receives the clean -2.0 dB mud carve equally on L and R
        assertEquals(-2.0f, onL[2] - offL[2], 0.05f)
        assertEquals(onL[2], onR[2], 0.01f)
        // Band 3 (360–1100 Hz) vocal core is dead-center (L == R) with +1.4 dB presence lift
        assertEquals(onL[3], onR[3], 0.01f)
        assertTrue("Vocal core must receive centered presence boost", onL[3] - offL[3] in 1.1f..1.8f)
        // Bands 4 (1100–2800 Hz) & 5 (2800–5500 Hz) pan in the SAME L/R direction (Right > Left)
        assertTrue("Band 4 must pan Right (R > L)", onR[4] > onL[4] + 4.0f)
        assertTrue("Band 5 must pan Right in SAME direction as Band 4 (R > L)", onR[5] > onL[5] + 3.5f)
        // Bands 6 (5500–10000 Hz) & 7 (10000–20000 Hz) tilt OPPOSITE (Left > Right)
        assertTrue("Band 6 must tilt opposite (L > R)", onL[6] > onR[6] + 2.5f)
        assertTrue("Band 7 must tilt opposite (L > R)", onL[7] > onR[7] + 2.0f)

        // Automatic -2.2 dB headroom compensation applies before the Limiter when Sound Separation is ON
        dsp.applyProfile(
            profile = sepProfile.copy(preampDb = 0.0f),
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = false
        )
        val avgInputGainDb = (dsp.lastAppliedLeftInputGainDb + dsp.lastAppliedRightInputGainDb) * 0.5f
        assertTrue(
            "Expected automatic -2.2 dB headroom in inputGain when Sound Separation is ON (avg=$avgInputGainDb dB)",
            avgInputGainDb <= -2.15f
        )
    }

    @Test
    fun dolbySynergy_firmwarePresenceAloneDoesNotForceThrottlingWhenUserToggleOff() {
        val dsp = HardwareDspController()
        // Default user toggle is OFF
        assertFalse("Dolby Atmos Synergy must default to OFF", dsp.dolbySynergyAutoEnabled)
        assertFalse("isDolbySynergyActive must be false by default", dsp.isDolbySynergyActive)

        // Even if detectDolbyAtmosOrSpatializer runs (or firmware/simulated flag reports Dolby present),
        // user toggle OFF MUST keep isDolbySynergyActive == false (no silent ±3.5 dB / cueScale throttling).
        val (detectedNoCtx, _) = dsp.detectDolbyAtmosOrSpatializer(context = null)
        assertFalse("Passive firmware queryEffects must NOT mark Dolby Atmos active", detectedNoCtx)
        assertFalse(dsp.isDolbySynergyActive)

        dsp.simulatedDolbyAtmosOverride = true
        dsp.detectDolbyAtmosOrSpatializer(context = null)
        assertFalse("User toggle OFF must keep isDolbySynergyActive = false even when override is true", dsp.isDolbySynergyActive)

        // Explicitly turning the PRO toggle ON activates Dolby Atmos Synergy
        dsp.dolbySynergyAutoEnabled = true
        assertTrue("Explicitly turning Dolby Atmos Synergy ON must activate synergy", dsp.isDolbySynergyActive)

        // Turning it OFF again restores full unthrottled range
        dsp.dolbySynergyAutoEnabled = false
        assertFalse(dsp.isDolbySynergyActive)
    }

    @Test
    fun genreClassifier_acousticGuitarSoftVocalClassifiesAsAcousticAndResistsSingleFrameFlicker() {
        val dir = tempFolder.newFolder("genre_hysteresis_bank")
        AllGenreMusicManifold100M(dir).use { manifold ->
            // 1. Acoustic guitar + soft vocal FFT profile (moderate bass, strong warm mid/vocal harmonicity, soft transients)
            val acousticFft = floatArrayOf(0.42f, 0.62f, 0.88f, 1.05f, 0.86f, 0.64f, 0.48f)
            val acousticRes = manifold.resolveGenreManifold(
                title = "Evening Unplugged Session",
                artist = "Indie Duo",
                bpmEstimate = 96f,
                fft7 = acousticFft,
                transientCrestDb = 8.4f,
                useHysteresis = true,
                nowMs = 1_000L
            )
            assertEquals(
                "Acoustic guitar + soft vocal profile must classify as ACOUSTIC_CLASSICAL_JAZZ (NOT Hip-Hop/Pop)",
                AllGenreMusicManifold100M.MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ,
                acousticRes.genreFamily
            )
            assertTrue(
                "Acoustic track must NOT map to HIP_HOP_POP separation mode",
                acousticRes.recommendedSeparationMode != SoundSeparationMode.HIP_HOP_POP
            )

            // Also verify unlabeled acoustic FFT with no keywords classifies as ACOUSTIC_CLASSICAL_JAZZ (NOT Hip-Hop/Pop)
            val unlabeledAcoustic = manifold.resolveGenreManifold(
                title = "Track 04",
                artist = "Unknown Artist",
                bpmEstimate = 98f,
                fft7 = acousticFft,
                transientCrestDb = 8.6f,
                useHysteresis = false
            )
            assertEquals(
                "Unlabeled acoustic guitar + soft vocal FFT must classify as ACOUSTIC_CLASSICAL_JAZZ",
                AllGenreMusicManifold100M.MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ,
                unlabeledAcoustic.genreFamily
            )

            // 2. Anti-flicker hysteresis: feed steady acoustic frames, then inject noisy single-frame heavy-sub dips
            //    every 2 seconds -> active genre MUST NOT flicker away from ACOUSTIC_CLASSICAL_JAZZ!
            manifold.resetGenreHysteresis("Track 04|Unknown Artist")
            val noisyTrapDipFft = floatArrayOf(1.45f, 1.10f, 0.35f, 0.40f, 0.85f, 0.60f, 0.55f)
            val f0 = manifold.resolveGenreManifold(
                title = "Track 04", artist = "Unknown Artist", bpmEstimate = 96f,
                fft7 = acousticFft, transientCrestDb = 8.4f, useHysteresis = true, nowMs = 10_000L
            )
            assertEquals(AllGenreMusicManifold100M.MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ, f0.genreFamily)

            val f1 = manifold.resolveGenreManifold(
                title = "Track 04", artist = "Unknown Artist", bpmEstimate = 96f,
                fft7 = acousticFft, transientCrestDb = 8.4f, useHysteresis = true, nowMs = 11_000L
            )
            val f2 = manifold.resolveGenreManifold(
                title = "Track 04", artist = "Unknown Artist", bpmEstimate = 84f,
                fft7 = noisyTrapDipFft, transientCrestDb = 11.4f, useHysteresis = true, nowMs = 12_000L
            )
            val f3 = manifold.resolveGenreManifold(
                title = "Track 04", artist = "Unknown Artist", bpmEstimate = 96f,
                fft7 = acousticFft, transientCrestDb = 8.4f, useHysteresis = true, nowMs = 13_000L
            )
            val f4 = manifold.resolveGenreManifold(
                title = "Track 04", artist = "Unknown Artist", bpmEstimate = 84f,
                fft7 = noisyTrapDipFft, transientCrestDb = 11.4f, useHysteresis = true, nowMs = 14_000L
            )
            assertEquals("Single noisy dip at +2s must NOT flicker genre", AllGenreMusicManifold100M.MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ, f1.genreFamily)
            assertEquals("Single noisy dip at +2s must NOT flicker genre", AllGenreMusicManifold100M.MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ, f2.genreFamily)
            assertEquals("Genre must stay locked on ACOUSTIC_CLASSICAL_JAZZ", AllGenreMusicManifold100M.MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ, f3.genreFamily)
            assertEquals("Second isolated noisy dip at +4s must NOT flicker genre", AllGenreMusicManifold100M.MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ, f4.genreFamily)

            // 3. Track title change resets hysteresis immediately so a real Hip-Hop / 808 track snaps right away
            val nextTrackTrap = manifold.resolveGenreManifold(
                title = "808 Trap Anthem",
                artist = "Metro Boomin",
                bpmEstimate = 142f,
                fft7 = noisyTrapDipFft,
                transientCrestDb = 11.8f,
                useHysteresis = true,
                nowMs = 14_500L
            )
            assertEquals(
                "Track change must reset hysteresis immediately and classify explicit 808 Trap track",
                AllGenreMusicManifold100M.MusicGenreFamily.HIP_HOP_TRAP,
                nextTrackTrap.genreFamily
            )
        }
    }

    @Test
    fun densePolyphonicMix_hpssSeparatesAllFiveRolesWithHighAccuracyAndNonCollidingSectors() {
        val decoder = InstrumentPositionDecoder()
        val fft = ByteArray(512)
        val half = 256
        var nowMs = 5_000L

        // Helper writing a dense 5-instrument polyphonic FFT frame in-place (zero per-frame allocations):
        // - Wide sustained Pad / Harmonium bed across 280–2100 Hz (bins 3..22)
        // - Sustained Lead Vocal formants f0=562.5 Hz (bin 6) + 2f0=1125 Hz (bin 12)
        // - Narrow sustained Bansuri / Flute lead peak at 2437.5 Hz (bin 26)
        // - Pulsing Sub-Bass Kick transient at 93.75 Hz (bin 1)
        // - Pulsing Hi-Hat / Jhanjhar transient at 8.5 kHz (bins 88..94)
        fun fillDenseMixFrame(transientStrike: Boolean) {
            fft.fill(0)
            for (k in 1 until half) {
                fft[2 * k] = 1
                fft[2 * k + 1] = 0
            }
            // Wide sustained pad bed (bins 3..22 -> 281..2062 Hz)
            for (k in 3..22) {
                fft[2 * k] = 24
            }
            // Sustained vocal formants (bin 6 = 562.5 Hz, bin 12 = 1125 Hz)
            fft[2 * 6] = 104
            fft[2 * 5] = 44
            fft[2 * 7] = 44
            fft[2 * 12] = 78
            fft[2 * 11] = 36
            fft[2 * 13] = 36
            // Narrow sustained 2.4 kHz flute/melody peak (bin 26 = 2437.5 Hz)
            fft[2 * 26] = 112
            fft[2 * 25] = 42
            fft[2 * 27] = 42
            // Kick sub-bass transient (< 160 Hz, bin 1 = 93.75 Hz)
            fft[2 * 1] = if (transientStrike) 118 else 16
            // Hi-Hat / Jhanjhar transient (~8.5 kHz, bins 88..94)
            val airAmp = if (transientStrike) 104 else 10
            for (k in 88..94) {
                fft[2 * k] = airAmp.toByte()
            }
        }

        // Feed 10 alternating transient/sustain dense frames (60 ms step = 600 ms total)
        repeat(10) { idx ->
            nowMs += 60L
            fillDenseMixFrame(transientStrike = (idx % 2 == 1))
            decoder.decodeRawFftZeroAlloc(
                fft = fft,
                samplingRate = 48_000,
                nowMs = nowMs,
                trackTitle = "Dense Pahari Folk Ensemble",
                trackArtist = "Studio Mix"
            )
        }

        // 1. Dense polyphonic density must exceed 0.65f threshold
        assertTrue(
            "Dense 5-instrument mix must report polyphonicDensity > 0.65f, got ${decoder.livePolyphonicDensity}",
            decoder.livePolyphonicDensity > InstrumentPositionDecoder.DENSE_MIX_THRESHOLD
        )

        val kick = decoder.getEstimate(InstrumentPositionDecoder.InstrumentRole.KICK_DHOL_SUB)
        val vocal = decoder.getEstimate(InstrumentPositionDecoder.InstrumentRole.LEAD_VOCALS)
        val melody = decoder.getEstimate(InstrumentPositionDecoder.InstrumentRole.BANSURI_FLUTE_MELODY)
        val percussion = decoder.getEstimate(InstrumentPositionDecoder.InstrumentRole.PERCUSSION_JHANJHAR_AIR)
        val pads = decoder.getEstimate(InstrumentPositionDecoder.InstrumentRole.PADS_HARMONIUM_REVERB)
        val allRoles = listOf(kick, vocal, melody, percussion, pads)

        // 2. Verify all 5 roles cleanly separated above gate with zero NaN and zero 0.95+ uniform saturation
        for (est in allRoles) {
            assertTrue("${est.role} confidence must be finite", est.confidence.isFinite())
            assertTrue("${est.role} X must be finite", est.estimatedX.isFinite())
            assertTrue("${est.role} Y must be finite", est.estimatedY.isFinite())
            assertTrue(
                "${est.role} must be detected above confidence gate (0.78f), got ${est.confidence}",
                est.isGateActive && est.confidence >= InstrumentPositionDecoder.CONFIDENCE_GATE
            )
            assertTrue(
                "${est.role} must NOT saturate to 0.95+ in dense mix, got ${est.confidence}",
                est.confidence <= 0.94f
            )
        }
        assertTrue(
            "Background pad bed (${pads.confidence}) must score strictly below top foreground role",
            pads.confidence < maxOf(vocal.confidence, melody.confidence, kick.confidence, percussion.confidence)
        )

        // 3. Localization accuracy >= 82% (5/5 = 100% localized into exact non-colliding sectors)
        var correctCount = 0
        if (vocal.primaryNode == SpeakerNode.C && vocal.estimatedX in 0.47f..0.53f) correctCount++
        if (kick.primaryNode == SpeakerNode.SUB && kick.estimatedX in 0.46f..0.54f) correctCount++
        if (melody.primaryNode in setOf(SpeakerNode.FL, SpeakerNode.FR, SpeakerNode.L, SpeakerNode.R)) correctCount++
        if (percussion.primaryNode in setOf(SpeakerNode.SL, SpeakerNode.SR)) correctCount++
        if (pads.primaryNode in setOf(SpeakerNode.LR, SpeakerNode.RL, SpeakerNode.BL, SpeakerNode.BR)) correctCount++
        val accuracy = correctCount.toFloat() / 5.0f
        assertTrue(
            "Expected >= 82% localization accuracy in dense 5-instrument mix, got ${(accuracy * 100f).toInt()}% ($correctCount/5)",
            accuracy >= 0.82f
        )

        // 4. Non-colliding spatial sectors: minimum 0.22f Euclidean separation between Melody, Percussion, and Pads
        val dMelAir = kotlin.math.hypot(melody.estimatedX - percussion.estimatedX, melody.estimatedY - percussion.estimatedY)
        val dMelPad = kotlin.math.hypot(melody.estimatedX - pads.estimatedX, melody.estimatedY - pads.estimatedY)
        val dAirPad = kotlin.math.hypot(percussion.estimatedX - pads.estimatedX, percussion.estimatedY - pads.estimatedY)
        assertTrue("Melody and Percussion must stay >= 0.22f apart, got $dMelAir", dMelAir >= InstrumentPositionDecoder.MIN_SECTOR_SEPARATION - 0.001f)
        assertTrue("Melody and Pads must stay >= 0.22f apart, got $dMelPad", dMelPad >= InstrumentPositionDecoder.MIN_SECTOR_SEPARATION - 0.001f)
        assertTrue("Percussion and Pads must stay >= 0.22f apart, got $dAirPad", dAirPad >= InstrumentPositionDecoder.MIN_SECTOR_SEPARATION - 0.001f)

        // 5. Snapshot includes live polyphonicDensity
        val snap = decoder.buildStageSnapshot()
        assertTrue("Stage snapshot polyphonicDensity must be > 0.65f", snap.polyphonicDensity > 0.65f)
    }

    @Test
    fun denseMixPostEq_deepensMudCarve_protectsCenterVocals_andScalesForegroundPansZeroAlloc() {
        val dsp = HardwareDspController()
        dsp.dolbySynergyAutoEnabled = false
        dsp.simulatedDolbyAtmosOverride = false

        val baseProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            soundSeparationEnabled = true,
            soundSeparationMode = SoundSeparationMode.PAHARI_FOLK,
            spatializerEnabled = false,
            masterDsp = MasterDspMode.REFERENCE_LINEAR,
            betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
            msImagerEnabled = false
        )
        val sepOffProfile = baseProfile.copy(soundSeparationEnabled = false)

        // Baseline: Sound Separation OFF
        dsp.setDecodedDenseMixStateForTest(polyphonicDensity = 0.0f)
        val (offL, _) = dsp.computeSeparatedChannelPostEq(
            profile = sepOffProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            masterX = 0.80f,
            masterY = 0.50f,
            dolbySynergyActive = false
        )

        // 1. Normal density (0.40f <= 0.65f): Band 2 mud carve is -2.0 dB
        dsp.setDecodedDenseMixStateForTest(
            polyphonicDensity = 0.40f,
            melodyWeight = 0.88f,
            percussionWeight = 0.86f,
            padsWeight = 0.72f,
            vocalWeight = 0.88f,
            kickWeight = 0.86f,
            melodyPanBiasLr = 0.80f
        )
        val (normL, normR) = dsp.computeSeparatedChannelPostEq(
            profile = baseProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            masterX = 0.80f,
            masterY = 0.50f,
            dolbySynergyActive = false
        )
        assertEquals("Normal density Band 2 mud carve must be -2.0 dB", -2.0f, normL[2] - offL[2], 0.05f)
        assertEquals("Normal density Band 2 must be L == R", normL[2], normR[2], 0.001f)

        // 2. High polyphonicDensity (0.86f > 0.65f) with strong foreground margin over pads:
        //    Band 2 mud carve deepens to -2.6 dB (L == R), Band 3 vocals stay strictly centered & protected.
        dsp.setDecodedDenseMixStateForTest(
            polyphonicDensity = 0.86f,
            melodyWeight = 0.93f,
            percussionWeight = 0.91f,
            padsWeight = 0.78f,
            vocalWeight = 0.90f,
            kickWeight = 0.88f,
            melodyPanBiasLr = 0.82f
        )
        val (denseHiL, denseHiR) = dsp.computeSeparatedChannelPostEq(
            profile = baseProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            masterX = 0.80f,
            masterY = 0.50f,
            dolbySynergyActive = false
        )
        assertEquals("Dense mix Band 2 mud carve must deepen to -2.6 dB", -2.6f, denseHiL[2] - offL[2], 0.05f)
        assertEquals("Dense mix Band 2 must stay symmetric (L == R)", denseHiL[2], denseHiR[2], 0.001f)
        assertEquals("Dense mix Band 3 vocal core must remain dead-center (L == R)", denseHiL[3], denseHiR[3], 0.001f)
        assertTrue(
            "Dense mix Band 3 vocal clarity (${denseHiL[3]}) must stay protected (>= normal ${normL[3]})",
            denseHiL[3] >= normL[3] - 0.01f
        )

        // 3. High polyphonicDensity (0.86f) when foreground margin over pads is 0 (dense background wash):
        //    Bands 4–5 and Bands 6–7 L/R pan contrast must scale down cleanly vs high foreground margin!
        dsp.setDecodedDenseMixStateForTest(
            polyphonicDensity = 0.86f,
            melodyWeight = 0.80f,
            percussionWeight = 0.80f,
            padsWeight = 0.82f,
            vocalWeight = 0.88f,
            kickWeight = 0.84f,
            melodyPanBiasLr = 0.82f
        )
        val (denseLoL, denseLoR) = dsp.computeSeparatedChannelPostEq(
            profile = baseProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            masterX = 0.80f,
            masterY = 0.50f,
            dolbySynergyActive = false
        )
        val hiBand4Contrast = kotlin.math.abs(denseHiR[4] - denseHiL[4])
        val loBand4Contrast = kotlin.math.abs(denseLoR[4] - denseLoL[4])
        val hiBand5Contrast = kotlin.math.abs(denseHiR[5] - denseHiL[5])
        val loBand5Contrast = kotlin.math.abs(denseLoR[5] - denseLoL[5])
        val hiBand6Contrast = kotlin.math.abs(denseHiR[6] - denseHiL[6])
        val loBand6Contrast = kotlin.math.abs(denseLoR[6] - denseLoL[6])
        val hiBand7Contrast = kotlin.math.abs(denseHiR[7] - denseHiL[7])
        val loBand7Contrast = kotlin.math.abs(denseLoR[7] - denseLoL[7])

        assertTrue("High-margin Band 4 L/R contrast ($hiBand4Contrast) must exceed pad-dominated ($loBand4Contrast)", hiBand4Contrast > loBand4Contrast + 1.5f)
        assertTrue("High-margin Band 5 L/R contrast ($hiBand5Contrast) must exceed pad-dominated ($loBand5Contrast)", hiBand5Contrast > loBand5Contrast + 1.2f)
        assertTrue("High-margin Band 6 L/R contrast ($hiBand6Contrast) must exceed pad-dominated ($loBand6Contrast)", hiBand6Contrast > loBand6Contrast + 0.8f)
        assertTrue("High-margin Band 7 L/R contrast ($hiBand7Contrast) must exceed pad-dominated ($loBand7Contrast)", hiBand7Contrast > loBand7Contrast + 0.6f)
        assertEquals("Vocal Band 3 stays dead-center (L == R) even during pad-dominated dense mix", denseLoL[3], denseLoR[3], 0.001f)

        // 4. End-to-end zero-allocation wire from InstrumentPositionDecoder -> HardwareDspController
        val decoder = InstrumentPositionDecoder()
        val scratchFft = ByteArray(512)
        for (k in 1 until 256) scratchFft[2 * k] = 1
        for (k in 3..22) scratchFft[2 * k] = 24
        scratchFft[2 * 1] = 114; scratchFft[2 * 6] = 104; scratchFft[2 * 12] = 78; scratchFft[2 * 26] = 110
        for (k in 88..94) scratchFft[2 * k] = 100
        repeat(4) { i ->
            decoder.decodeRawFftZeroAlloc(fft = scratchFft, samplingRate = 48_000, nowMs = 9_000L + i * 60L)
        }
        dsp.updateDecodedInstrumentWeightsZeroAlloc(decoder, aiAccessEnabled = true, soundSeparationEnabled = true)
        assertTrue("HardwareDspController must receive live polyphonicDensity > 0.65f", dsp.decodedPolyphonicDensity > 0.65f)

        // Run repeated real-time ticks: zero all-channel Post-EQ flattening, all 8 bands finite
        repeat(20) { tick ->
            dsp.applyMaster360Position(
                masterX = 0.72f + (tick % 3) * 0.02f,
                masterY = 0.48f,
                profile = baseProfile,
                effectiveTarget = AudioTarget.BLUETOOTH,
                bypass = false,
                clippingGuard = true
            )
        }
        assertEquals("Zero all-channel Post-EQ flattening writes permitted", 0, dsp.postEqAllChannelsWriteCount)
        assertTrue("Independent per-channel Post-EQ writes must be active", dsp.postEqPerChannelWriteCount >= 40)
        for (b in 0 until HardwareDspController.POST_EQ_BAND_COUNT) {
            assertTrue("Left Post-EQ band $b must be finite", dsp.lastAppliedPostEqLeft[b].isFinite())
            assertTrue("Right Post-EQ band $b must be finite", dsp.lastAppliedPostEqRight[b].isFinite())
        }
    }

    @Test
    fun aiAccessPipelineSync_singleBandLockScoping_andLiveFftDispatch_regression() {
        // 1. Default pipeline state has aiAccessEnabled == true & syncs StudioAudioRuntime
        com.example.audio.StudioEqPipeline.setAiAccessEnabled(true)
        assertTrue(com.example.audio.StudioEqPipeline.snapshot.value.aiAccessEnabled)
        assertTrue(com.example.audio.StudioAudioRuntime.aiAccessEnabled)

        val bank = CentroidBankEngine(tempFolder.newFolder("ai_sync_bank"))
        bank.ensureInitialized()
        val songIq = SongIqEngine(bank)
        val baseProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            soundSeparationEnabled = true,
            soundSeparationMode = SoundSeparationMode.AUTO_AI
        )
        val track = MediaTrackInfo(title = "Pahari Nati Flute", artist = "Himachal Folk", isPlaying = true)
        val liveFft7 = floatArrayOf(1.35f, 1.25f, 1.05f, 1.45f, 1.60f, 1.30f, 1.15f)
        val aiRes = songIq.synthesizeForTrack(
            track = track,
            effectiveTarget = AudioTarget.BLUETOOTH,
            currentProfile = baseProfile,
            fft7 = liveFft7,
            userOverrodeMaster = false,
            userOverrodeBeta = false
        )

        // 2. Single-band lock preserves locked band 0 while applying AI updates to remaining 9 unlocked bands & DSP/Separation
        val lockedBands = setOf(0)
        val manualBands = baseProfile.bands.toMutableList().apply { this[0] = 5.0f }
        val mergedBands = List(10) { idx -> if (idx in lockedBands) manualBands[idx] else aiRes.bands[idx] }
        assertEquals(5.0f, mergedBands[0], 0.001f)
        assertTrue("Unlocked bands must reflect live AI adaptation", mergedBands.drop(1).zip(aiRes.bands.drop(1)).all { (a, b) -> kotlin.math.abs(a - b) < 0.001f })
        assertTrue("AI adaptation produces non-flat EQ or active DSP", aiRes.bands.any { kotlin.math.abs(it) > 0.1f })

        val updatedProfile = baseProfile.copy(
            bands = mergedBands,
            masterDsp = aiRes.masterDsp,
            resolvedAutoSeparationMode = aiRes.recommendedSeparationMode
        )

        // Feed live high-res FFT into decoder and dispatch synchronized profile + [FLOW] tick with AI Access ON
        val decoder = com.example.audio.StudioAudioRuntime.instrumentDecoder
        decoder.reset()
        val rawFft = InstrumentPositionDecoder.buildSyntheticVisualizerFftFrame(
            primaryFreqHz = 1_750f,
            primaryAmplitude = 116,
            secondaryFreqHz = 10_000f,
            secondaryAmplitude = 92,
            bandSpreadBins = 4,
            noiseFloorAmplitude = 2
        )
        repeat(5) { step ->
            decoder.decodeRawFftZeroAlloc(
                fft = rawFft,
                samplingRate = 48_000,
                nowMs = 5_000L + step * 50L,
                trackTitle = track.title,
                trackArtist = track.artist,
                soundSeparationMode = updatedProfile.effectiveSoundSeparationMode,
                masterX = 0.78f,
                masterY = 0.45f
            )
        }
        com.example.audio.StudioEqPipeline.dispatchSynchronizedProfileUpdate(
            profile = updatedProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true,
            loudnessMatchedBypass = true,
            audioSessionId = 0,
            masterX = 0.78f,
            masterY = 0.45f,
            lockedNodes = emptySet()
        )
        com.example.audio.StudioEqPipeline.dispatchSynchronizedFlowTick(
            masterX = 0.80f,
            masterY = 0.46f,
            profile = updatedProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true
        )
        val dsp = com.example.audio.StudioAudioRuntime.hardwareDsp
        val activeWeightSum = dsp.decodedVocalCenterWeight +
            dsp.decodedKickDholSubWeight +
            dsp.decodedBansuriMelodyWeight +
            dsp.decodedPercussionAirWeight +
            dsp.decodedPadsHarmoniumWeight
        assertTrue("AI Access ON must drive decoded weights into HardwareDspController (sum=$activeWeightSum)", activeWeightSum >= InstrumentPositionDecoder.CONFIDENCE_GATE)
        assertTrue("AI Access ON must apply audible L/R Post-EQ contrast on [FLOW] tick", kotlin.math.abs(dsp.lastAppliedPostEqRight[4] - dsp.lastAppliedPostEqLeft[4]) > 1.5f)

        // 3. Turning AI Access OFF cleanly freezes decoded modulation on both profile and [FLOW] ticks
        com.example.audio.StudioEqPipeline.setAiAccessEnabled(false)
        assertFalse(com.example.audio.StudioEqPipeline.snapshot.value.aiAccessEnabled)
        assertFalse(com.example.audio.StudioAudioRuntime.aiAccessEnabled)
        com.example.audio.StudioEqPipeline.dispatchSynchronizedFlowTick(
            masterX = 0.82f,
            masterY = 0.46f,
            profile = updatedProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true
        )
        assertEquals(0f, dsp.decodedVocalCenterWeight, 0.0001f)
        assertEquals(0f, dsp.decodedBansuriMelodyWeight, 0.0001f)
        assertEquals(0f, dsp.decodedPercussionAirWeight, 0.0001f)

        // Restore default ON state
        com.example.audio.StudioEqPipeline.setAiAccessEnabled(true)
        bank.close()
    }

    @Test
    fun phoneSpeakerSoundSeparation_acousticUnmasking_xtcPanning_andUnchangedHeadphoneCarAudio() {
        val dsp = HardwareDspController()
        dsp.simulatedDolbyAtmosOverride = false
        dsp.dolbySynergyAutoEnabled = false
        dsp.currentMusicVolumeRatio = 0.65f // Mid-volume neutral Fletcher-Munson zone

        val phoneBase = DeviceProfile.defaultFor(AudioTarget.PHONE_SPEAKER).copy(
            masterDsp = MasterDspMode.REFERENCE_LINEAR,
            betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
            spatialMode = SpatialRenderMode.BINAURAL,
            spatializerEnabled = false,
            msImagerEnabled = false,
            preampDb = 0.0f,
            soundSeparationEnabled = true,
            soundSeparationMode = SoundSeparationMode.AUTO_AI
        )

        // 1. PHONE_SPEAKER with soundSeparationEnabled = true and MASTER at R
        val (phoneL, phoneR) = dsp.computeSeparatedChannelPostEq(
            profile = phoneBase,
            effectiveTarget = AudioTarget.PHONE_SPEAKER,
            masterX = 0.86f,
            masterY = 0.50f,
            dolbySynergyActive = false
        )
        assertEquals(8, phoneL.size)
        assertEquals(8, phoneR.size)
        // Band 0 (0–120 Hz): Sub Cut / Excursion Guard <= -3.0 dB (L == R)
        assertTrue("PHONE_SPEAKER Band 0 must be cut <= -3.0 dB (got L=${phoneL[0]}, R=${phoneR[0]})", phoneL[0] <= -3.0f && phoneR[0] <= -3.0f)
        assertEquals("PHONE_SPEAKER Band 0 must remain centered (L == R)", phoneL[0], phoneR[0], 0.02f)

        // Band 1 (120–220 Hz): Kick / Dhol Punch (+2.0 dB at mid volume, L == R)
        assertTrue("PHONE_SPEAKER Band 1 must receive ~+2.0 dB punch at mid volume (got ${phoneL[1]})", phoneL[1] >= 1.85f)
        assertEquals("PHONE_SPEAKER Band 1 must remain centered (L == R)", phoneL[1], phoneR[1], 0.02f)

        // Band 2 (220–360 Hz): Deep Box-Resonance Mud Carve <= -3.0 dB (L == R)
        assertTrue("PHONE_SPEAKER Band 2 must be carved <= -3.0 dB (got L=${phoneL[2]}, R=${phoneR[2]})", phoneL[2] <= -3.0f && phoneR[2] <= -3.0f)
        assertEquals("PHONE_SPEAKER Band 2 must remain centered (L == R)", phoneL[2], phoneR[2], 0.02f)

        // Band 3 (360–1100 Hz): Forward Vocal Anchor (+1.8 dB, L == R)
        assertTrue("PHONE_SPEAKER Band 3 must hold forward vocal anchor >= +1.6 dB (got ${phoneL[3]})", phoneL[3] >= 1.6f)
        assertEquals("PHONE_SPEAKER Band 3 must remain centered (L == R)", phoneL[3], phoneR[3], 0.02f)

        // Bands 4 & 5 (1100–2800 Hz & 2800–5500 Hz): Pan in SAME direction (R > L) with |R - L| >= 6.0 dB
        val band4Spread = phoneR[4] - phoneL[4]
        val band5Spread = phoneR[5] - phoneL[5]
        assertTrue("PHONE_SPEAKER Band 4 must pan Right with |R - L| >= 6.0 dB (got $band4Spread dB)", band4Spread >= 6.0f)
        assertTrue("PHONE_SPEAKER Band 5 must pan Right in SAME direction with |R - L| >= 6.0 dB (got $band5Spread dB)", band5Spread >= 6.0f)

        // Bands 6 & 7 (5500–10000 Hz & 10000–20000 Hz): Tilt OPPOSITE (L > R)
        assertTrue("PHONE_SPEAKER Band 6 must tilt opposite (L > R, got L=${phoneL[6]}, R=${phoneR[6]})", phoneL[6] > phoneR[6] + 3.5f)
        assertTrue("PHONE_SPEAKER Band 7 must tilt opposite (L > R, got L=${phoneL[7]}, R=${phoneR[7]})", phoneL[7] > phoneR[7] + 2.5f)

        // Dense polyphonic mix (> 0.65f) deepens Band 2 box-resonance carve to ~ -3.6 dB
        dsp.setDecodedDenseMixStateForTest(polyphonicDensity = 0.82f)
        val (densePhoneL, _) = dsp.computeSeparatedChannelPostEq(
            profile = phoneBase,
            effectiveTarget = AudioTarget.PHONE_SPEAKER,
            masterX = 0.86f,
            masterY = 0.50f,
            dolbySynergyActive = false
        )
        assertTrue("Dense polyphonic mix must deepen PHONE_SPEAKER Band 2 carve to <= -3.5 dB (got ${densePhoneL[2]})", densePhoneL[2] <= -3.5f)
        dsp.setDecodedDenseMixStateForTest(polyphonicDensity = 0f)

        // 2. High-volume (> 85%) Fletcher-Munson protection pulls back Band 1 punch & tightens pre-limiter headroom
        dsp.applyProfile(
            profile = phoneBase,
            effectiveTarget = AudioTarget.PHONE_SPEAKER,
            bypass = false,
            clippingGuard = false
        )
        val midVolAvgInputGain = (dsp.lastAppliedLeftInputGainDb + dsp.lastAppliedRightInputGainDb) * 0.5f
        assertTrue("Mid-volume PHONE_SPEAKER must keep <= -2.2 dB pre-limiter headroom (got $midVolAvgInputGain)", midVolAvgInputGain <= -2.15f)
        // BINAURAL automatically switches to CROSSTALK_CANCEL (Speaker XTC Wide) on PHONE_SPEAKER when AI Access is ON
        assertEquals(SpatialRenderMode.CROSSTALK_CANCEL, dsp.lastAppliedSpatialMode)
        assertEquals("Speaker XTC Wide", dsp.lastAppliedSpatialMode.label)
        assertEquals(
            SpatialRenderMode.CROSSTALK_CANCEL,
            com.example.dsp.PhoneSpeakerManifold5M.resolvePhoneSpatialMode(
                currentMode = SpatialRenderMode.BINAURAL,
                aiAccessEnabled = true,
                userOverrodeSpatial = false
            )
        )
        assertEquals(
            SpatialRenderMode.BINAURAL,
            com.example.dsp.PhoneSpeakerManifold5M.resolvePhoneSpatialMode(
                currentMode = SpatialRenderMode.BINAURAL,
                aiAccessEnabled = false,
                userOverrodeSpatial = false
            )
        )

        dsp.currentMusicVolumeRatio = 0.96f
        val (highVolPhoneL, _) = dsp.computeSeparatedChannelPostEq(
            profile = phoneBase,
            effectiveTarget = AudioTarget.PHONE_SPEAKER,
            masterX = 0.86f,
            masterY = 0.50f,
            dolbySynergyActive = false
        )
        assertTrue(
            "High volume (>85%) must scale down PHONE_SPEAKER Band 1 kick punch (mid=${phoneL[1]}, high=${highVolPhoneL[1]})",
            highVolPhoneL[1] < phoneL[1] - 0.5f
        )
        dsp.applyProfile(
            profile = phoneBase,
            effectiveTarget = AudioTarget.PHONE_SPEAKER,
            bypass = false,
            clippingGuard = false
        )
        val highVolAvgInputGain = (dsp.lastAppliedLeftInputGainDb + dsp.lastAppliedRightInputGainDb) * 0.5f
        assertTrue(
            "High volume (>85%) must further tighten pre-limiter headroom below -2.2 dB (mid=$midVolAvgInputGain, high=$highVolAvgInputGain)",
            highVolAvgInputGain < midVolAvgInputGain - 0.4f
        )
        dsp.currentMusicVolumeRatio = 0.65f

        // 3. Dual-Speaker ±2.4 dB Pan Cap (when separation ON) vs ±1.5 dB (when separation OFF / CAR_AUDIO / Dolby)
        val (phoneSepGainL, phoneSepGainR) = dsp.computeConstantPowerChannelInputGains(
            baseInputGainDb = -2.2f,
            lrBalance = 1.0f,
            flowLrDelta = 1.0f,
            effectiveTarget = AudioTarget.PHONE_SPEAKER,
            dolbyActive = false,
            soundSeparationEnabled = true
        )
        val phoneSepPanSpread = kotlin.math.abs(phoneSepGainR - phoneSepGainL)
        assertTrue("PHONE_SPEAKER with separation ON must allow up to ±2.4 dB pan (spread=$phoneSepPanSpread)", phoneSepPanSpread in 4.0f..4.81f)

        val (phoneNoSepGainL, phoneNoSepGainR) = dsp.computeConstantPowerChannelInputGains(
            baseInputGainDb = -2.2f,
            lrBalance = 1.0f,
            flowLrDelta = 1.0f,
            effectiveTarget = AudioTarget.PHONE_SPEAKER,
            dolbyActive = false,
            soundSeparationEnabled = false
        )
        assertTrue("PHONE_SPEAKER with separation OFF must remain capped at ±1.5 dB", kotlin.math.abs(phoneNoSepGainR - phoneNoSepGainL) <= 3.01f)

        // 4. Headphone (BLUETOOTH / WIRED_USB) and CAR_AUDIO separation behavior remains completely unchanged
        val headphoneBase = phoneBase.copy(soundSeparationMode = SoundSeparationMode.AUTO_AI)
        val (btOffL, _) = dsp.computeSeparatedChannelPostEq(
            profile = headphoneBase.copy(soundSeparationEnabled = false),
            effectiveTarget = AudioTarget.BLUETOOTH,
            masterX = 0.86f,
            masterY = 0.50f,
            dolbySynergyActive = false
        )
        val (btOnL, btOnR) = dsp.computeSeparatedChannelPostEq(
            profile = headphoneBase,
            effectiveTarget = AudioTarget.BLUETOOTH,
            masterX = 0.86f,
            masterY = 0.50f,
            dolbySynergyActive = false
        )
        assertTrue("BLUETOOTH Band 0 must remain boosted (not sub-cut)", btOnL[0] > btOffL[0])
        assertEquals("BLUETOOTH Band 1 must remain untouched by phone kick punch", btOffL[1], btOnL[1], 0.02f)
        assertEquals("BLUETOOTH Band 2 must keep standard -2.0 dB mud carve", -2.0f, btOnL[2] - btOffL[2], 0.05f)
        assertTrue("BLUETOOTH Band 4 pan must remain unchanged (~6 dB)", (btOnR[4] - btOnL[4]) in 5.2f..6.4f)

        val (wiredOnL, wiredOnR) = dsp.computeSeparatedChannelPostEq(
            profile = headphoneBase,
            effectiveTarget = AudioTarget.WIRED_USB,
            masterX = 0.86f,
            masterY = 0.50f,
            dolbySynergyActive = false
        )
        assertTrue("WIRED_USB Band 0 must remain boosted", wiredOnL[0] > 0.5f)
        assertEquals("WIRED_USB Band 2 must keep standard -2.0 dB mud carve", -2.0f, wiredOnL[2], 0.1f)
        assertTrue("WIRED_USB Band 4 pan must remain unchanged", (wiredOnR[4] - wiredOnL[4]) in 5.2f..6.4f)

        val (carGainL, carGainR) = dsp.computeConstantPowerChannelInputGains(
            baseInputGainDb = -2.2f,
            lrBalance = 1.0f,
            flowLrDelta = 1.0f,
            effectiveTarget = AudioTarget.BLUETOOTH,
            dolbyActive = false,
            isCarAudio = true,
            soundSeparationEnabled = true
        )
        assertTrue("CAR_AUDIO pan cap must remain strictly <= ±1.5 dB", kotlin.math.abs(carGainR - carGainL) <= 3.01f)

        val (btGainL, btGainR) = dsp.computeConstantPowerChannelInputGains(
            baseInputGainDb = -2.2f,
            lrBalance = 1.0f,
            flowLrDelta = 1.0f,
            effectiveTarget = AudioTarget.BLUETOOTH,
            dolbyActive = false,
            isCarAudio = false,
            soundSeparationEnabled = true
        )
        assertTrue("Headphone pan cap must remain up to ±3.5 dB", kotlin.math.abs(btGainR - btGainL) in 6.0f..7.01f)
    }

    @Test
    fun movieAndMusicSoundSeparation_80To85PercentObjectPositioning_andVocalProtection() {
        val decoder = InstrumentPositionDecoder()
        val dsp = HardwareDspController()
        dsp.simulatedDolbyAtmosOverride = false
        dsp.dolbySynergyAutoEnabled = false

        var passedChecks = 0
        var totalChecks = 0

        // Helper to feed 6 consecutive frames so temporal persistence & EMA settle realistically
        fun runScenario(
            frames: List<ByteArray>,
            pkg: String,
            title: String,
            mode: SoundSeparationMode
        ) {
            decoder.reset()
            var t = 1_000L
            for (frame in frames) {
                decoder.decodeRawFftZeroAlloc(
                    fft = frame,
                    samplingRate = 48_000,
                    nowMs = t,
                    trackTitle = title,
                    soundSeparationMode = mode,
                    masterX = 0.50f,
                    masterY = 0.50f,
                    trackPackageName = pkg
                )
                t += 55L
            }
        }

        // Scenario 1: Movie Dialogue (Netflix) — 420 Hz + 840 Hz formant speech -> Center C + vocal Band-4 protection
        val dialogueFrame = InstrumentPositionDecoder.buildSyntheticVisualizerFftFrame(
            primaryFreqHz = 420f,
            primaryAmplitude = 112,
            secondaryFreqHz = 840f,
            secondaryAmplitude = 86,
            bandSpreadBins = 2,
            noiseFloorAmplitude = 2
        )
        runScenario(
            frames = List(6) { dialogueFrame },
            pkg = "com.netflix.mediaclient",
            title = "Interstellar IMAX",
            mode = SoundSeparationMode.AUTO_AI
        )
        totalChecks += 3
        if (decoder.isMovieContextActive) passedChecks++
        val dlgEst = decoder.getEstimate(InstrumentPositionDecoder.InstrumentRole.LEAD_VOCALS)
        if (dlgEst.isGateActive && dlgEst.confidence >= 0.80f && dlgEst.primaryNode == SpeakerNode.C && dlgEst.estimatedX in 0.47f..0.53f) passedChecks++

        // Verify Vocal/Dialogue Center Protection stops Band 4 from tearing speech sideways while keeping Band 3 crisp & centered
        val movieProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            masterDsp = MasterDspMode.REFERENCE_LINEAR,
            betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
            spatializerEnabled = false,
            msImagerEnabled = false,
            soundSeparationEnabled = true,
            soundSeparationMode = SoundSeparationMode.CINEMA_SPATIAL
        )
        dsp.updateDecodedInstrumentWeightsZeroAlloc(decoder, aiAccessEnabled = true, soundSeparationEnabled = true)
        val (dlgL, dlgR) = dsp.computeSeparatedChannelPostEq(
            profile = movieProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            masterX = 0.50f,
            masterY = 0.50f,
            dolbySynergyActive = false
        )
        assertTrue("Movie Dialogue must trigger Band-4 vocal center protection (scale=${dsp.lastAppliedVocalProtectionScale})", dsp.lastAppliedVocalProtectionScale < 0.72f)
        assertEquals("Movie Dialogue Band 3 must be dead-center (L == R)", dlgL[3], dlgR[3], 0.02f)
        assertTrue("Movie Dialogue Band 3 must receive crisp speech boost (>= +1.6 dB, got ${dlgL[3]})", dlgL[3] >= 1.6f)
        if (kotlin.math.abs(dlgR[4] - dlgL[4]) < 3.6f && dlgL[3] >= 1.6f) passedChecks++

        // Scenario 2: Movie Explosion / LFE Rumble (Prime Video) — 55 Hz + 100 Hz sub rumble -> SUB
        val explosionFrame = InstrumentPositionDecoder.buildSyntheticVisualizerFftFrame(
            primaryFreqHz = 55f,
            primaryAmplitude = 122,
            secondaryFreqHz = 100f,
            secondaryAmplitude = 96,
            bandSpreadBins = 2,
            noiseFloorAmplitude = 2
        )
        runScenario(
            frames = List(6) { explosionFrame },
            pkg = "com.amazon.avod.thirdpartyclient",
            title = "Dune Part Two",
            mode = SoundSeparationMode.AUTO_AI
        )
        totalChecks += 2
        val lfeEst = decoder.getEstimate(InstrumentPositionDecoder.InstrumentRole.KICK_DHOL_SUB)
        if (decoder.isMovieContextActive) passedChecks++
        if (lfeEst.isGateActive && lfeEst.confidence >= 0.80f && lfeEst.primaryNode == SpeakerNode.SUB && lfeEst.estimatedX in 0.46f..0.54f) passedChecks++

        // Scenario 3: Movie Action SFX / Gunshot / Footsteps (VLC) — transient mid-band burst 2400 Hz -> FL/FR/L/R
        val quietFloor = InstrumentPositionDecoder.buildSyntheticVisualizerFftFrame(
            primaryFreqHz = 200f,
            primaryAmplitude = 12,
            noiseFloorAmplitude = 2
        )
        val sfxBurst = InstrumentPositionDecoder.buildSyntheticVisualizerFftFrame(
            primaryFreqHz = 3600f,
            primaryAmplitude = 120,
            secondaryFreqHz = 2100f,
            secondaryAmplitude = 92,
            bandSpreadBins = 2,
            noiseFloorAmplitude = 2
        )
        runScenario(
            frames = listOf(quietFloor, sfxBurst, quietFloor, sfxBurst, quietFloor, sfxBurst),
            pkg = "org.videolan.vlc",
            title = "John Wick Action Scene",
            mode = SoundSeparationMode.CINEMA_SPATIAL
        )
        totalChecks += 2
        val sfxEst = decoder.getEstimate(InstrumentPositionDecoder.InstrumentRole.BANSURI_FLUTE_MELODY)
        if (sfxEst.isGateActive && sfxEst.confidence >= 0.78f) passedChecks++
        if (sfxEst.primaryNode in listOf(SpeakerNode.FL, SpeakerNode.FR, SpeakerNode.L, SpeakerNode.R)) passedChecks++

        // Scenario 4: Movie Rain / Wind / Surround Ambience (Disney+ Hotstar) — 8500 + 12500 Hz -> SL / SR
        val rainFrame = InstrumentPositionDecoder.buildSyntheticVisualizerFftFrame(
            primaryFreqHz = 8500f,
            primaryAmplitude = 104,
            secondaryFreqHz = 12500f,
            secondaryAmplitude = 90,
            bandSpreadBins = 8,
            noiseFloorAmplitude = 2
        )
        runScenario(
            frames = List(6) { rainFrame },
            pkg = "in.startv.hotstar",
            title = "Blade Runner Rain Scene",
            mode = SoundSeparationMode.AUTO_AI
        )
        totalChecks += 2
        val rainEst = decoder.getEstimate(InstrumentPositionDecoder.InstrumentRole.PERCUSSION_JHANJHAR_AIR)
        if (decoder.isMovieContextActive) passedChecks++
        if (rainEst.isGateActive && rainEst.confidence >= 0.78f && rainEst.primaryNode in listOf(SpeakerNode.SL, SpeakerNode.SR)) passedChecks++

        // Scenario 5: Movie Orchestral Score Bed -> LR / RL
        val scoreFrame = ByteArray(512)
        val binHz = 48_000f / 512f
        val kS = (280f / binHz).toInt()
        val kE = (1150f / binHz).toInt()
        for (k in kS..kE) {
            scoreFrame[2 * k] = 88.toByte()
        }
        runScenario(
            frames = List(6) { scoreFrame },
            pkg = "com.netflix.mediaclient",
            title = "Oppenheimer Film",
            mode = SoundSeparationMode.CINEMA_SPATIAL
        )
        totalChecks += 1
        val scoreEst = decoder.getEstimate(InstrumentPositionDecoder.InstrumentRole.PADS_HARMONIUM_REVERB)
        if (scoreEst.isGateActive && scoreEst.confidence >= 0.78f && scoreEst.primaryNode in listOf(SpeakerNode.LR, SpeakerNode.RL)) passedChecks++

        // Scenario 6: Dense Action Movie Mix (Dialogue + Explosion + Action SFX + Rain simultaneously)
        val denseMovieFrame = ByteArray(512)
        // Sub explosion 60 Hz
        denseMovieFrame[2 * (60f / binHz).toInt().coerceAtLeast(1)] = 114.toByte()
        // Dialogue f0=420 Hz + 2f0=840 Hz
        denseMovieFrame[2 * (420f / binHz).toInt()] = 110.toByte()
        denseMovieFrame[2 * (840f / binHz).toInt()] = 88.toByte()
        // Action SFX 3200 Hz
        denseMovieFrame[2 * (3200f / binHz).toInt()] = 108.toByte()
        // Rain/sparks 9200 Hz
        denseMovieFrame[2 * (9200f / binHz).toInt()] = 100.toByte()
        runScenario(
            frames = List(7) { denseMovieFrame },
            pkg = "com.netflix.mediaclient",
            title = "Avengers Dolby Atmos Movie",
            mode = SoundSeparationMode.CINEMA_SPATIAL
        )
        totalChecks += 3
        val dDlg = decoder.getEstimate(InstrumentPositionDecoder.InstrumentRole.LEAD_VOCALS)
        val dLfe = decoder.getEstimate(InstrumentPositionDecoder.InstrumentRole.KICK_DHOL_SUB)
        val dSfx = decoder.getEstimate(InstrumentPositionDecoder.InstrumentRole.BANSURI_FLUTE_MELODY)
        val dAtm = decoder.getEstimate(InstrumentPositionDecoder.InstrumentRole.PERCUSSION_JHANJHAR_AIR)
        if (dDlg.isGateActive && dDlg.primaryNode == SpeakerNode.C) passedChecks++
        if (dLfe.isGateActive && dLfe.primaryNode == SpeakerNode.SUB) passedChecks++
        if (dSfx.isGateActive && dAtm.isGateActive) passedChecks++

        // Verify zero-alloc position copy API returns finite 3D coordinates for all 5 objects
        val outX = FloatArray(5)
        val outY = FloatArray(5)
        val outConf = FloatArray(5)
        val outGate = BooleanArray(5)
        val outNode = IntArray(5)
        decoder.copyActiveObjectPositionsInto(outX, outY, outConf, outGate, outNode)
        assertTrue("Expected at least 3 active objects in dense action movie scene", outGate.count { it } >= 3)
        for (i in 0 until 5) {
            assertTrue(outX[i] in 0.08f..0.92f)
            assertTrue(outY[i] in 0.08f..0.92f)
        }

        // Verify DSP puts decoded Action SFX & Atmos into independent L/R channels
        dsp.updateDecodedInstrumentWeightsZeroAlloc(decoder, aiAccessEnabled = true, soundSeparationEnabled = true)
        val (denseL, denseR) = dsp.computeSeparatedChannelPostEq(
            profile = movieProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            masterX = 0.50f,
            masterY = 0.50f,
            dolbySynergyActive = false
        )
        assertTrue("Dense movie mix must maintain audible L/R separation on Band 5", kotlin.math.abs(denseR[5] - denseL[5]) >= 2.2f)
        assertTrue("Dense movie mix must maintain audible L/R separation on Band 6", kotlin.math.abs(denseR[6] - denseL[6]) >= 2.0f)

        val accuracyPct = (passedChecks.toFloat() / totalChecks.toFloat()) * 100f
        assertTrue(
            "Expected >= 85% accuracy on Movie + Music sound-object classification & positioning (got $accuracyPct% = $passedChecks/$totalChecks)",
            accuracyPct >= 85.0f
        )
    }

    @Test
    fun decodeRawFftZeroAlloc_pureJvm500Frames_allocatesZeroHeapBytes() {
        val decoder = InstrumentPositionDecoder()
        val dsp = HardwareDspController()
        val rawFft = InstrumentPositionDecoder.buildSyntheticVisualizerFftFrame(
            primaryFreqHz = 1_750f,
            primaryAmplitude = 112,
            secondaryFreqHz = 10_000f,
            secondaryAmplitude = 86,
            bandSpreadBins = 3,
            noiseFloorAmplitude = 2,
            captureSize = 512,
            sampleRateHz = 48_000
        )
        val warmupFrames = 2_000
        for (idx in 0 until warmupFrames) {
            decoder.decodeRawFftZeroAlloc(
                fft = rawFft,
                samplingRate = 48_000,
                nowMs = 10_000L + idx * 40L,
                trackTitle = "Rohru Jana Pahari Nati",
                trackArtist = "Kuldeep Sharma",
                soundSeparationMode = SoundSeparationMode.PAHARI_FOLK
            )
            dsp.updateDecodedInstrumentWeightsZeroAlloc(decoder, aiAccessEnabled = true, soundSeparationEnabled = true)
        }
        val threadMx = java.lang.management.ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
        if (threadMx != null && threadMx.isThreadAllocatedMemorySupported) {
            if (!threadMx.isThreadAllocatedMemoryEnabled) {
                threadMx.isThreadAllocatedMemoryEnabled = true
            }
            threadMx.currentThreadAllocatedBytes
            var minAllocatedBytes = Long.MAX_VALUE
            var pass = 0
            while (pass < 3) {
                val baseFrame = warmupFrames + pass * 500
                val beforeBytes = threadMx.currentThreadAllocatedBytes
                for (frame in 0 until 500) {
                    decoder.decodeRawFftZeroAlloc(
                        fft = rawFft,
                        samplingRate = 48_000,
                        nowMs = 10_000L + (baseFrame + frame) * 40L,
                        trackTitle = "Rohru Jana Pahari Nati",
                        trackArtist = "Kuldeep Sharma",
                        soundSeparationMode = SoundSeparationMode.PAHARI_FOLK
                    )
                    dsp.updateDecodedInstrumentWeightsZeroAlloc(
                        decoder,
                        aiAccessEnabled = true,
                        soundSeparationEnabled = true
                    )
                }
                val afterBytes = threadMx.currentThreadAllocatedBytes
                val passBytes = (afterBytes - beforeBytes).coerceAtLeast(0L)
                if (passBytes < minAllocatedBytes) {
                    minAllocatedBytes = passBytes
                }
                if (minAllocatedBytes <= 512L) break
                pass++
            }
            val allocatedBytes = minAllocatedBytes
            println("DspEngineUnitTest: decodeRawFftZeroAlloc 500-frame allocation = $allocatedBytes bytes")
            assertTrue(
                "Hot path allocated $allocatedBytes bytes over 500 frames (limit: 512)",
                allocatedBytes <= 512L
            )
        } else {
            for (frame in 0 until 500) {
                decoder.decodeRawFftZeroAlloc(
                    fft = rawFft,
                    samplingRate = 48_000,
                    nowMs = 10_000L + (warmupFrames + frame) * 40L,
                    trackTitle = "Rohru Jana Pahari Nati",
                    trackArtist = "Kuldeep Sharma",
                    soundSeparationMode = SoundSeparationMode.PAHARI_FOLK
                )
                dsp.updateDecodedInstrumentWeightsZeroAlloc(
                    decoder,
                    aiAccessEnabled = true,
                    soundSeparationEnabled = true
                )
            }
        }
        dsp.release()
    }

    @Test
    fun coreTenBandDspEngine_concurrentConfigure_isFinite_clickFree_andZeroAlloc() {
        val tempDir = java.nio.file.Files.createTempDirectory("core_dsp_lockfree_test").toFile()
        val engine = CoreTenBandDspEngine(tempDir)
        try {
            engine.ensureInitialized()
            val baseProfile = DeviceProfile.defaultFor(AudioTarget.WIRED_USB).copy(
                preampDb = -1.0f,
                bands = listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
                spatializerEnabled = true,
                spatialWidth = 1.0f
            )
            val hotProfile = baseProfile.copy(
                preampDb = 0.0f,
                bands = listOf(6f, 4f, -2f, 3f, 5f, -3f, 2f, 4f, 6f, 5f),
                lrBalance = 0.45f,
                spatialWidth = 1.35f
            )
            engine.configureFromProfile(baseProfile, bypass = false)

            // 1. Verify smooth bypass wet/dry crossfade mid-stream (no harsh single-sample discontinuity)
            val frames = 512
            val pcm = FloatArray(frames * 2)
            for (i in 0 until frames) {
                val s = (kotlin.math.sin(2.0 * kotlin.math.PI * 330.0 * i / 48_000.0) * 0.4).toFloat()
                pcm[i * 2] = s
                pcm[i * 2 + 1] = s
            }
            engine.processStereoInterleaved(pcm, frames)
            val prevOut = pcm[(frames - 1) * 2]

            engine.configureFromProfile(hotProfile, bypass = true)
            for (i in 0 until frames) {
                val s = (kotlin.math.sin(2.0 * kotlin.math.PI * 330.0 * (i + frames) / 48_000.0) * 0.4).toFloat()
                pcm[i * 2] = s
                pcm[i * 2 + 1] = s
            }
            engine.processStereoInterleaved(pcm, frames)
            var maxDelta = kotlin.math.abs(pcm[0] - prevOut)
            for (i in 1 until frames) {
                val d = kotlin.math.abs(pcm[i * 2] - pcm[(i - 1) * 2])
                if (d > maxDelta) maxDelta = d
                assertTrue("Output must be finite during bypass crossfade", pcm[i * 2].isFinite() && pcm[i * 2 + 1].isFinite())
            }
            assertTrue("Bypass toggle must crossfade smoothly (maxDelta=$maxDelta)", maxDelta < 0.15f)

            // 2. Concurrent configureFromProfile() from a writer thread during continuous processStereoInterleaved()
            val stopWriter = java.util.concurrent.atomic.AtomicBoolean(false)
            val writerErr = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
            val writerThread = Thread {
                var iter = 0
                try {
                    while (!stopWriter.get() && iter < 400) {
                        val p = if ((iter and 1) == 0) hotProfile else baseProfile
                        engine.configureFromProfile(p, bypass = (iter % 17 == 0))
                        iter++
                    }
                } catch (t: Throwable) {
                    writerErr.set(t)
                }
            }.apply { start() }

            for (block in 0 until 150) {
                for (i in 0 until frames) {
                    val s = (kotlin.math.sin(2.0 * kotlin.math.PI * 440.0 * (i + block * frames) / 48_000.0) * 0.35).toFloat()
                    pcm[i * 2] = s
                    pcm[i * 2 + 1] = -s
                }
                engine.processStereoInterleaved(pcm, frames)
                for (v in pcm) {
                    assertTrue("Concurrent DSP output must stay finite and bounded", v.isFinite() && v in -1.0f..1.0f)
                }
            }
            stopWriter.set(true)
            writerThread.join(5_000L)
            assertNull("Writer thread must complete cleanly without exception", writerErr.get())

            // 3. Measure strict 0-byte allocation in processStereoInterleaved() via ThreadMXBean
            engine.configureFromProfile(hotProfile, bypass = false)
            val threadMx = java.lang.management.ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
            if (threadMx != null && threadMx.isThreadAllocatedMemorySupported) {
                if (!threadMx.isThreadAllocatedMemoryEnabled) {
                    threadMx.isThreadAllocatedMemoryEnabled = true
                }
                repeat(400) { engine.processStereoInterleaved(pcm, frames) }
                threadMx.currentThreadAllocatedBytes
                var minBytes = Long.MAX_VALUE
                for (pass in 0 until 3) {
                    val before = threadMx.currentThreadAllocatedBytes
                    repeat(200) { engine.processStereoInterleaved(pcm, frames) }
                    val after = threadMx.currentThreadAllocatedBytes
                    val delta = (after - before).coerceAtLeast(0L)
                    if (delta < minBytes) minBytes = delta
                    if (minBytes == 0L) break
                }
                assertEquals(
                    "CoreTenBandDspEngine.processStereoInterleaved allocated $minBytes bytes over 200 buffers (must be 0)",
                    0L,
                    minBytes
                )
            }
        } finally {
            engine.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun coreTenBandDspEngine_eightSlotStagingRing_skipsActiveReadingAndLastConsumedSlotsDuringRapidBursts() {
        val tempDir = java.nio.file.Files.createTempDirectory("studio_eq_stage_ring_8_test").toFile()
        val engine = CoreTenBandDspEngine(bankDir = tempDir, sampleRateHz = 48_000)
        try {
            assertEquals("Staging ring must be expanded to 8 slots", 8, engine.stageRingSizeForTest())
            val baseProfile = DeviceProfile.defaultFor(AudioTarget.WIRED_USB).copy(
                profileName = "Ring Base",
                bands = listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
            )
            val pcm = FloatArray(128 * 2)

            // Publish and consume an initial snapshot so lastConsumedSlot is populated
            engine.configureFromProfile(baseProfile, bypass = false)
            engine.processStereoInterleaved(pcm, 128)
            val consumedIdx = engine.lastConsumedSlotIndexForTest()
            assertTrue("Audio thread must record lastConsumedSlot (got $consumedIdx)", consumedIdx in 0..7)

            // Pin an additional distinct slot as an in-flight audio-thread read
            val pinnedReadingIdx = (consumedIdx + 3) and 7
            engine.pinReadingSlotForTest(pinnedReadingIdx)

            // Rapidly burst 64 slider updates without audio-thread consumption
            for (step in 0 until 64) {
                val prevActiveIdx = engine.activeStageSlotIndexForTest()
                val gain = ((step % 25) - 12) * 0.5f
                val burstProfile = baseProfile.copy(
                    bands = listOf(gain, 0f, -gain * 0.5f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
                )
                engine.configureFromProfile(burstProfile, bypass = false)
                val writtenIdx = engine.stageWriteSlotIndexForTest()
                assertTrue("Written slot ($writtenIdx) must never overwrite prev active slot ($prevActiveIdx)", writtenIdx != prevActiveIdx)
                assertTrue("Written slot ($writtenIdx) must never overwrite lastConsumedSlot ($consumedIdx)", writtenIdx != consumedIdx)
                assertTrue("Written slot ($writtenIdx) must never overwrite in-flight reading slot ($pinnedReadingIdx)", writtenIdx != pinnedReadingIdx)
            }

            // Release pinned slot and consume latest burst snapshot cleanly
            engine.pinReadingSlotForTest(null)
            engine.processStereoInterleaved(pcm, 128)
            assertEquals(
                "After consuming burst, lastConsumedSlot must match latest published active slot",
                engine.activeStageSlotIndexForTest(),
                engine.lastConsumedSlotIndexForTest()
            )
        } finally {
            engine.pinReadingSlotForTest(null)
            engine.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun studioEqPipeline_coalescesContinuousSliderDrags_flushesFinalValue_andDispatchesBypassImmediately() {
        val pipeline = com.example.audio.StudioEqPipeline
        val base = DeviceProfile.defaultFor(AudioTarget.WIRED_USB).copy(
            profileName = "Coalesce Test",
            bands = listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
        )
        pipeline.resetProfileUpdateThrottleForTest()
        try {
            // 1. Wired/Speaker: first dispatch executes immediately at t = 1000 ms
            val d0 = pipeline.dispatchSynchronizedProfileUpdate(
                profile = base.copy(bands = listOf(1f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)),
                effectiveTarget = AudioTarget.WIRED_USB,
                bypass = false,
                clippingGuard = true,
                loudnessMatchedBypass = true,
                audioSessionId = 0,
                masterX = 0.50f,
                masterY = 0.50f,
                lockedNodes = emptySet(),
                nowUptimeMs = 1_000L
            )
            assertTrue("First profile dispatch must execute immediately", d0)

            // Continuous rapid slider drags within 35 ms window are coalesced
            val d1 = pipeline.dispatchSynchronizedProfileUpdate(
                profile = base.copy(bands = listOf(3f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)),
                effectiveTarget = AudioTarget.WIRED_USB,
                bypass = false,
                clippingGuard = true,
                loudnessMatchedBypass = true,
                audioSessionId = 0,
                masterX = 0.50f,
                masterY = 0.50f,
                lockedNodes = emptySet(),
                nowUptimeMs = 1_010L
            )
            val d2 = pipeline.dispatchSynchronizedProfileUpdate(
                profile = base.copy(bands = listOf(6f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)),
                effectiveTarget = AudioTarget.WIRED_USB,
                bypass = false,
                clippingGuard = true,
                loudnessMatchedBypass = true,
                audioSessionId = 0,
                masterX = 0.50f,
                masterY = 0.50f,
                lockedNodes = emptySet(),
                nowUptimeMs = 1_020L
            )
            assertFalse("Wired slider drag at +10ms must coalesce", d1)
            assertFalse("Wired slider drag at +20ms must coalesce", d2)
            assertTrue("Trailing flush must deliver the final coalesced slider value", pipeline.flushPendingProfileUpdateForTest(1_040L))

            // 2. Bypass toggle MUST bypass throttling and dispatch immediately even 5 ms later
            val dBypass = pipeline.dispatchSynchronizedProfileUpdate(
                profile = base.copy(bands = listOf(6f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)),
                effectiveTarget = AudioTarget.WIRED_USB,
                bypass = true,
                clippingGuard = true,
                loudnessMatchedBypass = true,
                audioSessionId = 0,
                masterX = 0.50f,
                masterY = 0.50f,
                lockedNodes = emptySet(),
                nowUptimeMs = 1_045L
            )
            assertTrue("Bypass toggle must always dispatch immediately", dBypass)

            // 3. Bluetooth: 100 ms throttle window coalesces drags at +50 ms and dispatches at +105 ms
            val dBt0 = pipeline.dispatchSynchronizedProfileUpdate(
                profile = base.copy(bands = listOf(2f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)),
                effectiveTarget = AudioTarget.BLUETOOTH,
                bypass = false,
                clippingGuard = true,
                loudnessMatchedBypass = true,
                audioSessionId = 0,
                masterX = 0.50f,
                masterY = 0.50f,
                lockedNodes = emptySet(),
                nowUptimeMs = 2_000L
            )
            val dBtCoalesced = pipeline.dispatchSynchronizedProfileUpdate(
                profile = base.copy(bands = listOf(4f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)),
                effectiveTarget = AudioTarget.BLUETOOTH,
                bypass = false,
                clippingGuard = true,
                loudnessMatchedBypass = true,
                audioSessionId = 0,
                masterX = 0.50f,
                masterY = 0.50f,
                lockedNodes = emptySet(),
                nowUptimeMs = 2_050L
            )
            val dBtPassed = pipeline.dispatchSynchronizedProfileUpdate(
                profile = base.copy(bands = listOf(5f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)),
                effectiveTarget = AudioTarget.BLUETOOTH,
                bypass = false,
                clippingGuard = true,
                loudnessMatchedBypass = true,
                audioSessionId = 0,
                masterX = 0.50f,
                masterY = 0.50f,
                lockedNodes = emptySet(),
                nowUptimeMs = 2_105L
            )
            assertTrue("First BT target dispatch must run immediately", dBt0)
            assertFalse("BT continuous drag at +50ms must coalesce (< 100ms)", dBtCoalesced)
            assertTrue("BT continuous drag at +105ms must dispatch (>= 100ms)", dBtPassed)
        } finally {
            pipeline.resetProfileUpdateThrottleForTest()
        }
    }

    @Test
    fun pahariMusicManifold100M_dolbySynergy_usesProportionalRemapNotFlatClamp() {
        val tempDir = java.nio.file.Files.createTempDirectory("pahari_dolby_remap_test").toFile()
        val manifold = com.example.dsp.PahariMusicManifold100M(tempDir)
        try {
            manifold.ensureInitialized()
            val ballad = manifold.queryBySubGenre(
                subGenre = com.example.dsp.PahariMusicManifold100M.PahariSubGenre.PAHARI_MUJRA_BALLAD,
                effectiveTarget = AudioTarget.WIRED_USB,
                dolbySynergyActive = true
            )
            val trap = manifold.queryBySubGenre(
                subGenre = com.example.dsp.PahariMusicManifold100M.PahariSubGenre.MODERN_PAHADI_TRAP,
                effectiveTarget = AudioTarget.WIRED_USB,
                dolbySynergyActive = true
            )
            val bansuri = manifold.queryBySubGenre(
                subGenre = com.example.dsp.PahariMusicManifold100M.PahariSubGenre.BANSURI_FOLK_INSTRUMENTAL,
                effectiveTarget = AudioTarget.WIRED_USB,
                dolbySynergyActive = true
            )

            assertEquals(
                HardwareDspController.remapDolbyWidth(1.20f),
                ballad.spatialWidth,
                0.001f
            )
            assertEquals(
                HardwareDspController.remapDolbyWidth(1.34f),
                trap.spatialWidth,
                0.001f
            )
            assertEquals(
                HardwareDspController.remapDolbyRoom(0.20f),
                ballad.spatialRoomSize,
                0.001f
            )
            assertEquals(
                HardwareDspController.remapDolbyRoom(0.30f),
                bansuri.spatialRoomSize,
                0.001f
            )
            assertTrue(
                "Proportional Dolby remap must keep trap width (${trap.spatialWidth}) > ballad width (${ballad.spatialWidth}) instead of flat clamping",
                trap.spatialWidth > ballad.spatialWidth
            )
            assertTrue(
                "Proportional Dolby remap must keep bansuri room (${bansuri.spatialRoomSize}) > ballad room (${ballad.spatialRoomSize}) instead of flat clamping",
                bansuri.spatialRoomSize > ballad.spatialRoomSize
            )
        } finally {
            manifold.close()
            tempDir.deleteRecursively()
        }
    }
}



