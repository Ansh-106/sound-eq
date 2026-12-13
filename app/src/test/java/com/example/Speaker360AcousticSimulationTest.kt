package com.example

import com.example.audio.StudioAudioRuntime
import com.example.data.StudioStorageRepository
import com.example.data.YouTubeAudioSearchClient
import com.example.dsp.HardwareDspController
import com.example.dsp.Master360MotionEngine
import com.example.model.AudioTarget
import com.example.data.StudioStorageRepository.ByokCloudAiProvider
import com.example.model.ConnectedOutputKind
import com.example.model.DeviceProfile
import com.example.model.MasterOrbitMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max

/**
 * Full-chain acoustic & 360° orbital simulation verification for Phone Stereo Speakers
 * and Bluetooth Speakers, plus PoC regression tests for security & hidden-bug fixes.
 */
class Speaker360AcousticSimulationTest {

    private data class OrbitStepMetrics(
        val deg: Int,
        val mx: Float,
        val my: Float,
        val inL: Float,
        val inR: Float,
        val postL: FloatArray,
        val postR: FloatArray,
        val preEqMaxDb: Float,
        val subTotalDb: Float,
        val peakTotalDb: Float,
        val midIldDb: Float,    // R - L on 1.1-5.5 kHz (input + post)
        val airIldDb: Float,    // R - L on 5.5-20 kHz (input + post)
        val fullIldDb: Float,   // weighted R - L across 360-20k Hz
        val highShelfAvgDb: Float
    )

    private data class OrbitSummary(
        val steps: List<OrbitStepMetrics>,
        val front: OrbitStepMetrics,
        val right: OrbitStepMetrics,
        val rear: OrbitStepMetrics,
        val left: OrbitStepMetrics,
        val frontRearDelta: Float,
        val maxSubTotal: Float,
        val maxPeakTotal: Float,
        val maxMidJump: Float,
        val maxAirJump: Float,
        val maxBandJump: Float
    )

    private fun simulateFull360Orbit(
        label: String,
        kind: ConnectedOutputKind,
        target: AudioTarget,
        tickMs: Long,
        speed: Float = 0.62f,
        radius: Float = 0.28f
    ): OrbitSummary {
        val dsp = HardwareDspController()
        dsp.dolbySynergyAutoEnabled = false
        dsp.isCarAudioRoute = false
        dsp.isBluetoothEarbudsRoute = (kind == ConnectedOutputKind.BLUETOOTH_HEADPHONES)
        dsp.isBluetoothOutputRoute = (target == AudioTarget.BLUETOOTH)
        dsp.currentMusicVolumeRatio = 0.72f

        val profile = DeviceProfile.defaultForKind(kind, label)
        dsp.applyProfile(
            profile = profile,
            effectiveTarget = target,
            bypass = false,
            clippingGuard = true,
            masterXOverride = 0.50f,
            masterYOverride = 0.50f
        )

        val preBands = dsp.buildEffectivePreEqBands(profile, target)
        val preEqMax = preBands.maxOfOrNull { it.second } ?: 0f
        val preSub = preBands.take(2).maxOfOrNull { it.second } ?: 0f
        val mbcBand0 = dsp.resolveMbcBandSpec(0, profile, target == AudioTarget.BLUETOOTH, dolbySynergyActive = false)
        val mbcBand2 = dsp.resolveMbcBandSpec(2, profile, target == AudioTarget.BLUETOOTH, dolbySynergyActive = false)
        val mbcBand3 = dsp.resolveMbcBandSpec(3, profile, target == AudioTarget.BLUETOOTH, dolbySynergyActive = false)

        val results = ArrayList<OrbitStepMetrics>(24)
        var phase = 0f
        val stepsPerRev = ((2.0 * PI / (speed * (tickMs / 1000.0)))).toInt().coerceIn(24, 240)
        for (s in 0 until stepsPerRev) {
            phase = Master360MotionEngine.advancePhase(phase, tickMs, speed)
            val mx = Master360MotionEngine.computePositionX(phase, MasterOrbitMode.ORBIT_360, radius)
            val my = Master360MotionEngine.computePositionY(phase, MasterOrbitMode.ORBIT_360, radius)
            dsp.applyMaster360Position(mx, my, profile, target, bypass = false, clippingGuard = true)
        }

        var nextSampleDeg = 0
        var elapsedPhase = 0f
        phase = 0f
        var guard = 0
        while (nextSampleDeg < 360 && guard < 1000) {
            guard++
            val mx = Master360MotionEngine.computePositionX(phase, MasterOrbitMode.ORBIT_360, radius)
            val my = Master360MotionEngine.computePositionY(phase, MasterOrbitMode.ORBIT_360, radius)
            dsp.applyMaster360Position(mx, my, profile, target, bypass = false, clippingGuard = true)

            if (elapsedPhase >= nextSampleDeg * (PI / 180.0)) {
                val postL = dsp.lastAppliedPostEqLeft
                val postR = dsp.lastAppliedPostEqRight
                val inL = dsp.lastAppliedLeftInputGainDb
                val inR = dsp.lastAppliedRightInputGainDb
                val midIld = ((inR + (postR[4] + postR[5]) * 0.5f) - (inL + (postL[4] + postL[5]) * 0.5f))
                val airIld = ((inR + (postR[6] + postR[7]) * 0.5f) - (inL + (postL[6] + postL[7]) * 0.5f))
                val fullIld = (inR - inL) +
                    ((postR[4] - postL[4]) * 0.35f + (postR[5] - postL[5]) * 0.30f +
                        (postR[6] - postL[6]) * 0.20f + (postR[7] - postL[7]) * 0.15f)
                val highShelf = ((postL[4] + postR[4] + postL[5] + postR[5] + postL[6] + postR[6] + postL[7] + postR[7]) / 8f)
                val subTotal = max(inL, inR) + preSub + mbcBand0.postGainDb + max(postL[0], postR[0])
                val midPeak = max(inL, inR) + preEqMax + max(mbcBand2.postGainDb, mbcBand3.postGainDb) +
                    max(max(postL[4], postR[4]), max(postL[6], postR[6]))
                results.add(
                    OrbitStepMetrics(
                        deg = nextSampleDeg,
                        mx = mx,
                        my = my,
                        inL = inL,
                        inR = inR,
                        postL = postL,
                        postR = postR,
                        preEqMaxDb = preEqMax,
                        subTotalDb = subTotal,
                        peakTotalDb = max(subTotal, midPeak),
                        midIldDb = midIld,
                        airIldDb = airIld,
                        fullIldDb = fullIld,
                        highShelfAvgDb = highShelf
                    )
                )
                nextSampleDeg += 15
            }
            val prevPhase = phase
            phase = Master360MotionEngine.advancePhase(phase, tickMs, speed)
            val dPhi = if (phase >= prevPhase) (phase - prevPhase) else (phase + (2.0 * PI).toFloat() - prevPhase)
            elapsedPhase += dPhi
        }

        var maxMidJump = 0f
        var maxAirJump = 0f
        var maxPostJump = 0f
        var worstJumpDeg = 0
        for (i in 1 until results.size) {
            val prev = results[i - 1]
            val cur = results[i]
            val djMid = abs(cur.midIldDb - prev.midIldDb)
            val djAir = abs(cur.airIldDb - prev.airIldDb)
            if (djMid > maxMidJump) maxMidJump = djMid
            if (djAir > maxAirJump) {
                maxAirJump = djAir
                worstJumpDeg = cur.deg
            }
            for (b in 0 until 8) {
                maxPostJump = max(maxPostJump, abs(cur.postL[b] - prev.postL[b]))
                maxPostJump = max(maxPostJump, abs(cur.postR[b] - prev.postR[b]))
            }
        }
        val front = results.first { it.deg == 0 }
        val right = results.first { it.deg == 90 }
        val rear = results.first { it.deg == 180 }
        val left = results.first { it.deg == 270 }
        val frontRearDelta = front.highShelfAvgDb - rear.highShelfAvgDb
        val maxSubTotal = results.maxOf { it.subTotalDb }
        val maxPeakTotal = results.maxOf { it.peakTotalDb }

        println("=== SIM [$label] (tick=${tickMs}ms, preMax=${"%.1f".format(preEqMax)}dB, preSub=${"%.1f".format(preSub)}dB, mbc0=${"%.1f".format(mbcBand0.postGainDb)}dB) ===")
        println("  0° FRONT : in=(${"%.2f".format(front.inL)},${"%.2f".format(front.inR)}) midILD=${"%.2f".format(front.midIldDb)}dB airILD=${"%.2f".format(front.airIldDb)}dB fullILD=${"%.2f".format(front.fullIldDb)}dB hiShelf=${"%.2f".format(front.highShelfAvgDb)}dB")
        println(" 90° RIGHT : in=(${"%.2f".format(right.inL)},${"%.2f".format(right.inR)}) midILD=${"%.2f".format(right.midIldDb)}dB airILD=${"%.2f".format(right.airIldDb)}dB fullILD=${"%.2f".format(right.fullIldDb)}dB hiShelf=${"%.2f".format(right.highShelfAvgDb)}dB")
        println("180° REAR  : in=(${"%.2f".format(rear.inL)},${"%.2f".format(rear.inR)}) midILD=${"%.2f".format(rear.midIldDb)}dB airILD=${"%.2f".format(rear.airIldDb)}dB fullILD=${"%.2f".format(rear.fullIldDb)}dB hiShelf=${"%.2f".format(rear.highShelfAvgDb)}dB")
        println("270° LEFT  : in=(${"%.2f".format(left.inL)},${"%.2f".format(left.inR)}) midILD=${"%.2f".format(left.midIldDb)}dB airILD=${"%.2f".format(left.airIldDb)}dB fullILD=${"%.2f".format(left.fullIldDb)}dB hiShelf=${"%.2f".format(left.highShelfAvgDb)}dB")
        println("  SUMMARY  : frontRearDelta=${"%.2f".format(frontRearDelta)}dB | maxSubTotal=${"%.2f".format(maxSubTotal)}dB | maxPeakTotal=${"%.2f".format(maxPeakTotal)}dB | maxMidJump=${"%.2f".format(maxMidJump)}dB | maxAirJump=${"%.2f".format(maxAirJump)}dB(@${worstJumpDeg}°) | maxBandJump=${"%.2f".format(maxPostJump)}dB")

        return OrbitSummary(
            steps = results,
            front = front,
            right = right,
            rear = rear,
            left = left,
            frontRearDelta = frontRearDelta,
            maxSubTotal = maxSubTotal,
            maxPeakTotal = maxPeakTotal,
            maxMidJump = maxMidJump,
            maxAirJump = maxAirJump,
            maxBandJump = maxPostJump
        )
    }

    @Test
    fun verifyCoherentSmooth360SoundOnPhoneAndBluetoothSpeakers() {
        val phone = simulateFull360Orbit(
            label = "Phone Stereo Speakers",
            kind = ConnectedOutputKind.PHONE_SPEAKER,
            target = AudioTarget.PHONE_SPEAKER,
            tickMs = 80L
        )
        val btSpeaker = simulateFull360Orbit(
            label = "Bluetooth Speaker (JBL / BassBox)",
            kind = ConnectedOutputKind.BLUETOOTH_SPEAKER,
            target = AudioTarget.BLUETOOTH,
            tickMs = StudioAudioRuntime.BLUETOOTH_ORBIT_TICK_INTERVAL_MS
        )
        val btHeadphones = simulateFull360Orbit(
            label = "Bluetooth Headphones (Reference)",
            kind = ConnectedOutputKind.BLUETOOTH_HEADPHONES,
            target = AudioTarget.BLUETOOTH,
            tickMs = StudioAudioRuntime.BLUETOOTH_ORBIT_TICK_INTERVAL_MS
        )

        // 1. Phone Stereo Speakers: coherent 360° L/R imaging (NO backwards treble pull!),
        //    centered 0° Front & 180° Rear, smooth transitions, vivid Front-vs-Rear pinna depth.
        assertTrue("Phone 90° RIGHT midILD must pull strongly RIGHT (got ${phone.right.midIldDb})", phone.right.midIldDb > 7.0f)
        assertTrue("Phone 90° RIGHT airILD must move RIGHT with orbit, not backwards LEFT (was -1.16 dB; got ${phone.right.airIldDb})", phone.right.airIldDb > 0.65f)
        assertTrue("Phone 270° LEFT midILD must pull strongly LEFT (got ${phone.left.midIldDb})", phone.left.midIldDb < -7.0f)
        assertTrue("Phone 270° LEFT airILD must move LEFT with orbit, not backwards RIGHT (got ${phone.left.airIldDb})", phone.left.airIldDb < -0.65f)
        assertTrue("Phone 0° FRONT fullILD must stay centered (< 1.5 dB, got ${phone.front.fullIldDb})", abs(phone.front.fullIldDb) < 1.5f)
        assertTrue("Phone 180° REAR fullILD must stay centered (< 1.5 dB, got ${phone.rear.fullIldDb})", abs(phone.rear.fullIldDb) < 1.5f)
        assertTrue("Phone orbit must have smooth mid transitions (< 3.8 dB/15°, was 4.47 dB cliff; got ${phone.maxMidJump})", phone.maxMidJump < 3.8f)
        assertTrue("Phone orbit must have smooth air transitions (< 1.2 dB/15°, was 3.01 dB cliff; got ${phone.maxAirJump})", phone.maxAirJump < 1.2f)
        assertTrue("Phone Front-vs-Rear 3D pinna depth must be vivid (>= 4.8 dB, got ${phone.frontRearDelta})", phone.frontRearDelta >= 4.8f)

        // 2. Bluetooth Speaker: NO +19 dB sub-bass limiter slam, coherent 360° L/R imaging, centered 0°/180°, rich depth.
        assertTrue("BT Speaker maxSubTotal must NOT slam the limiter (< 12.5 dB, was 19.38 dB; got ${btSpeaker.maxSubTotal})", btSpeaker.maxSubTotal < 12.5f)
        assertTrue("BT Speaker 90° RIGHT midILD must pull strongly RIGHT (got ${btSpeaker.right.midIldDb})", btSpeaker.right.midIldDb > 8.0f)
        assertTrue("BT Speaker 90° RIGHT airILD must move RIGHT with orbit (got ${btSpeaker.right.airIldDb})", btSpeaker.right.airIldDb > 2.0f)
        assertTrue("BT Speaker 270° LEFT midILD must pull strongly LEFT (got ${btSpeaker.left.midIldDb})", btSpeaker.left.midIldDb < -8.0f)
        assertTrue("BT Speaker 270° LEFT airILD must move LEFT with orbit (got ${btSpeaker.left.airIldDb})", btSpeaker.left.airIldDb < -2.0f)
        assertTrue("BT Speaker 0° FRONT fullILD must stay centered (< 1.5 dB, got ${btSpeaker.front.fullIldDb})", abs(btSpeaker.front.fullIldDb) < 1.5f)
        assertTrue("BT Speaker 180° REAR fullILD must stay centered (< 1.5 dB, got ${btSpeaker.rear.fullIldDb})", abs(btSpeaker.rear.fullIldDb) < 1.5f)
        assertTrue("BT Speaker Front-vs-Rear 3D depth must be vivid (>= 4.5 dB, got ${btSpeaker.frontRearDelta})", btSpeaker.frontRearDelta >= 4.5f)

        // 3. Bluetooth Headphones Reference: remains coherent and vivid as well.
        assertTrue("BT Headphones 90° RIGHT airILD must move RIGHT (got ${btHeadphones.right.airIldDb})", btHeadphones.right.airIldDb > 2.0f)
        assertTrue("BT Headphones Front-vs-Rear 3D depth must be vivid (>= 4.5 dB, got ${btHeadphones.frontRearDelta})", btHeadphones.frontRearDelta >= 4.5f)
    }

    @Test
    fun pocVerifySsrfIpv6TunnelAndUrlValidationHardening() {
        // PoC 1: NAT64 well-known prefix embedding loopback 127.0.0.1 and cloud metadata 169.254.169.254
        val nat64Loopback = InetAddress.getByAddress(
            byteArrayOf(0x00, 0x64, 0xff.toByte(), 0x9b.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 127, 0, 0, 1)
        )
        val nat64Metadata = InetAddress.getByAddress(
            byteArrayOf(0x00, 0x64, 0xff.toByte(), 0x9b.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 169.toByte(), 254.toByte(), 169.toByte(), 254.toByte())
        )
        // PoC 2: 6to4 prefix embedding 127.0.0.1 (2002:7f00:0001::1)
        val sixToFourLoopback = InetAddress.getByAddress(
            byteArrayOf(0x20, 0x02, 127, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1)
        )
        // PoC 3: Deprecated IPv4-compatible IPv6 (::10.0.0.1) & Teredo (2001:0000::1)
        val ipv4CompatPrivate = InetAddress.getByAddress(
            byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 10, 0, 0, 1)
        )
        val teredo = InetAddress.getByAddress(
            byteArrayOf(0x20, 0x01, 0x00, 0x00, 0x41, 0x36, 0xe3.toByte(), 0x78, 0, 0, 0, 0, 0, 0, 0, 1)
        )
        // PoC 4: RFC 2544 benchmark range (198.18.0.1) & TEST-NET-1 (192.0.2.1)
        val rfc2544 = InetAddress.getByAddress(byteArrayOf(198.toByte(), 18, 0, 1))
        val testNet = InetAddress.getByAddress(byteArrayOf(192.toByte(), 0, 2, 1))
        // Legitimate public IPv4 (Google Public DNS 8.8.8.8) must remain allowed
        val publicIp = InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))

        assertTrue("NAT64 loopback must be blocked", YouTubeAudioSearchClient.isPrivateOrLocalInetAddress(nat64Loopback))
        assertTrue("NAT64 cloud metadata must be blocked", YouTubeAudioSearchClient.isPrivateOrLocalInetAddress(nat64Metadata))
        assertTrue("6to4 loopback must be blocked", YouTubeAudioSearchClient.isPrivateOrLocalInetAddress(sixToFourLoopback))
        assertTrue("IPv4-compatible private IPv6 must be blocked", YouTubeAudioSearchClient.isPrivateOrLocalInetAddress(ipv4CompatPrivate))
        assertTrue("Teredo tunnel IPv6 must be blocked", YouTubeAudioSearchClient.isPrivateOrLocalInetAddress(teredo))
        assertTrue("RFC 2544 benchmark IP must be blocked", YouTubeAudioSearchClient.isPrivateOrLocalInetAddress(rfc2544))
        assertTrue("TEST-NET IP must be blocked", YouTubeAudioSearchClient.isPrivateOrLocalInetAddress(testNet))
        assertFalse("Public IP 8.8.8.8 must be allowed", YouTubeAudioSearchClient.isPrivateOrLocalInetAddress(publicIp))

        // Backslash host-confusion and control-char URLs must be rejected
        assertNull(YouTubeAudioSearchClient.validateSafeHttpsUrl("https://evil.com\\@www.youtube.com/watch?v=123"))
        assertNull(YouTubeAudioSearchClient.validateSafeHttpsUrl("https://www.youtube.com/watch?v=123\r\nX-Injected: 1"))
    }

    @Test
    fun pocVerifyCyclicExceptionCauseChainDoesNotHang() {
        val e1 = RuntimeException("outer benign error")
        val e2 = RuntimeException("inner benign error", e1)
        // Construct an explicit cyclic cause graph via initCause on e1 -> e2
        e1.initCause(e2)
        // Must terminate immediately in bounded steps and return false (no infinite loop!)
        assertFalse(YouTubeAudioSearchClient.shouldTriggerInnerTubeFallback(e1))
    }

    @Test
    fun pocVerifyByokHeaderAndModelPathInjectionSanitization() {
        // Non-ASCII bullet/NBSP and CRLF header injection characters must be stripped
        val dirtyKey = "  sk-test\u00A0•key\r\nX-Evil: 1  "
        assertEquals("sk-testkeyX-Evil:1", StudioStorageRepository.sanitizeHttpHeaderApiKey(dirtyKey))

        // Path traversal / query injection in Gemini model name must fall back to default safe model
        val injectedGeminiModel = "../v1/projects/evil?alt=media#"
        assertEquals(
            ByokCloudAiProvider.GEMINI.defaultModel,
            StudioStorageRepository.sanitizeModelName(injectedGeminiModel, ByokCloudAiProvider.GEMINI)
        )
        // Valid Gemini model must be preserved
        assertEquals(
            "gemini-2.5-flash",
            StudioStorageRepository.sanitizeModelName("gemini-2.5-flash", ByokCloudAiProvider.GEMINI)
        )
        // Valid OpenAI-compatible slash model must be preserved, while path traversal is rejected
        assertEquals(
            "openai/gpt-4o-mini",
            StudioStorageRepository.sanitizeModelName("openai/gpt-4o-mini", ByokCloudAiProvider.OPENAI_COMPATIBLE)
        )
        assertEquals(
            ByokCloudAiProvider.OPENAI_COMPATIBLE.defaultModel,
            StudioStorageRepository.sanitizeModelName("openai/../evil", ByokCloudAiProvider.OPENAI_COMPATIBLE)
        )
    }
}
