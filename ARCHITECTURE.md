# Studio EQ — 4-Layer Android DSP & Acoustic Intelligence Architecture

**Target Platform:** Kotlin + Jetpack Compose (`minSdk = 26`, `compileSdk = 36.1`, `targetSdk = 36`)
**Memory & Power Budget:** `< 25 MB` Total Java Heap | `< 2 MB` per `MappedByteBuffer` Manifold | `0%` CPU & `0 FPS` on Silence / Screen-Off | 100% Local Offline (Zero Firebase, Zero `WAKE_LOCK`, Zero `RECEIVE_BOOT_COMPLETED`, Zero broad storage permissions)

---

## End-to-End 4-Layer Signal Flow Diagram

```text
[1. SENSORS & INPUTS]
  ├─ StudioAudioRuntime (Active Media Route API 33+ + Bluetooth A2DP Proxy)
  ├─ MediaSessionTrackListener (Active App, Song Title, Artist, Playback State)
  └─ AudioTelemetryMonitor (Live Visualizer FFT Spectrum, BPM, Onset Flux)
         │
         ▼
[2. AI BRAIN & ZERO-HEAP MANIFOLDS (< 25 MB Total Heap)]
  ├─ DeviceMediaAgent ──► DeviceAcousticManifold100M + PhoneSpeakerManifold5M + DeviceCalibrationEngine
  ├─ SongIqEngine ──────► PahariMusicManifold100M + AllGenreMusicManifold100M
  ├─ InstrumentPositionDecoder (80%+ Live Instrument-to-Speaker Guesser)
  └─ AbsoluteSoundManifold1B (1B Unified Decision Space combining all above)
         │
         ▼
[3. HARDWARE DSP & SPATIAL ENGINE (Zero-Dropout In-Place Updates)]
  ├─ HardwareDspController (DynamicsProcessing: 10-Band / 15-Band / PEQ)
  ├─ Industry Rack (M/S Imager, Sub-Bass Exciter, Multiband Glue, -0.5 dBTP Limiter)
  ├─ Sound Separation (4-Layer Frequency + Mid/Side Routing to 13 [FLOW] Nodes)
  └─ Safety Guards (Dolby Atmos Synergy ±3.5 dB Cap, Zero Volume-Dip, Pin-ON Locks)
         │
         ▼
[4. UI & SYSTEM CONTROLS]
  ├─ EQ Tab (10/15-Band/PEQ, Live RTA Overlay, AUDIO TARGET MEMORY, APO .txt)
  ├─ DSP Tab (7 Master + 6 Beta Modes, Industry Rack, Presets, A/B Match)
  ├─ FLOW Tab (360° 13-Node Radar, Pipe-Squeeze Animation, Sound Separation)
  ├─ PRO Tab (AI Access, Per-App Auto-Profiles, Permissions, Dolby Synergy)
  └─ StudioEqTileService (Animated Quick Settings Tile -> StudioAudioService)
```

---

## Layer-by-Layer Module Responsibilities

### Layer 1: Sensors, Permissions & Hardware Inputs
- **`StudioAudioRuntime.kt`:**
  - Queries true active media routing via `AudioManager.getAudioDevicesForAttributes(USAGE_MEDIA)` (API 33+) and asynchronous `BluetoothAdapter.getProfileProxy(..., BluetoothProfile.A2DP)`.
  - Never calls `BluetoothManager.getConnectedDevices(A2DP)` and never falls back to arbitrary `bondedDevices`.
  - Cleanly closes all broadcast receivers, A2DP proxies, and read-only `MappedByteBuffer` / `FileChannel` banks inside `releaseHardwareAndBanks()`.
- **`MediaSessionTrackListener.kt`:**
  - Tracks active media controllers in a thread-safe `ConcurrentHashMap<MediaSession.Token, ...>` guarded by `controllersLock`.
  - Ignores paused or secondary notifications while another media session is actively `STATE_PLAYING`.
- **`AudioTelemetryMonitor.kt`:**
  - Captures real-time `Visualizer` FFT magnitudes (`captureLock`), computes 7-band acoustic energy, BPM, and low-band onset flux with zero per-frame heap allocations, and suspends polling immediately when audio is silent or the screen turns off.
- **`StudioEqPipeline.kt`:**
  - Orchestrates Layers 1 -> 2 -> 3 -> 4 and publishes unified `StateFlow<PipelineSnapshot>` state to `StudioEqViewModel`, `StudioAudioService`, and `StudioEqTileService`.

### Layer 2: AI Brain, Zero-Heap Manifolds & Instrument Decoder (`< 25 MB` Heap)
- **`DeviceMediaAgent.kt` & `DeviceCalibrationEngine.kt`:**
  - Classifies and calibrates all 7 hardware classes (`PHONE_SPEAKER`, `PARTY_SPEAKER`, `BLUETOOTH_EARBUDS`, `HEADPHONES`, `USB_DAC`, `CAR_AUDIO`, and `HOME_THEATER` / `BUS_PA_SYSTEM`) using speaker-first priority so portable Bluetooth speakers (`Boult BassBox Q60`, JBL, boAt Stone) always map to `PARTY_SPEAKER` (`Speaker XTC Wide`) and never `CAR_AUDIO`.
  - Automatically purges stale speaker-to-`CAR_AUDIO` cache entries on startup unless explicitly locked via `Change Type`.
- **`DeviceAcousticManifold100M.kt` & `PhoneSpeakerManifold5M.kt`:**
  - Zero-heap memory-mapped device calibration banks (`< 2 MB` each) providing driver roll-off, cabinet resonance cuts, micro-Haas anti-comb-filtering delays, and `< 140 Hz` mono sub-bass anchors in `< 5 ms`.
- **`SongIqEngine.kt`, `PahariMusicManifold100M.kt`, `AllGenreMusicManifold100M.kt` & `AbsoluteSoundManifold1B.kt`:**
  - Combines the 100M Pahari Acoustic Manifold (Fast Nati, Pahari Mujra, Pahadi Pop/Trap, Bansuri Folk), the 100M All-Genre Music Manifold (Electronic/EDM, Hip-Hop/Trap, Pop/Bollywood, Rock/Metal/Live, Acoustic/Classical/Jazz, Gaming/Cinema/Podcast), and the 1B Unified Acoustic Manifold (`AbsoluteSoundManifold1B`) off the Main thread on `Dispatchers.IO`.
- **`InstrumentPositionDecoder.kt`:**
  - Zero-allocation real-time FFT + harmonic/transient decoder achieving `>= 80%` mix-stage localization accuracy across 5 instrument roles (`KICK_DHOL_SUB -> SUB/BL/BR`, `LEAD_VOCALS -> C`, `BANSURI_FLUTE_MELODY -> FL/FR/L/R`, `PERCUSSION_JHANJHAR_AIR -> SL/SR`, `HARMONIUM_SYNTH_PAD -> LR/RL/BL/BR`) with `>= 0.78f` confidence gating and EMA smoothing.

### Layer 3: Hardware DSP, Sound Separation & Safety Guards
- **`HardwareDspController.kt`:**
  - Updates Android `DynamicsProcessing` (API 28+) and fallback `Equalizer` in place with zero audio dropouts across `10-Band`, `15-Band`, and `Parametric PEQ` (including imported 11–15 band Equalizer APO `.txt` curves with strictly ascending center frequencies).
  - Drives the Industry Rack (`M/S Imager`, `Sub-Bass Exciter`, `Multiband Glue & Transient Punch`, `-0.5 dBTP` True-Peak Limiter), 7 Master DSP Modes, 6 Beta DSP Modes, and 4-layer Genre-Aware `Sound Separation` (`Auto AI`, `Electronic / EDM`, `Pahari / Folk`, `Hip-Hop / Pop`, `Rock / Live`, `Cinema / Spatial`).
  - Enforces dynamic 2D Euclidean proximity speaker weights from `MASTER`, asymmetric `flowLrDelta` panning caps per device class, Zero Volume-Dip preamp bounds (`-2.0..0.0 dB`), `Pin-ON` ("Build Around It") locks, and Dolby Atmos Synergy `±3.5 dB` caps.

### Layer 4: UI & System Controls
- **`EqualizerScreen.kt` (`[EQ]`):** 10-Band, 15-Band, and Parametric PEQ with live RTA overlay, per-band manual locks, `AUDIO TARGET MEMORY` with `Change Type` override, and Equalizer APO `.txt` import/export.
- **`DspEffectsScreen.kt` (`[DSP]`):** 7 Master DSP modes, 6 Beta DSP modes, Industry Rack, 19+ Industry & User Presets, and level-matched `A/B` bypass.
- **`FlowSpeakerMapScreen.kt` (`[FLOW]`):** 360° 13-node radar with subtle geometric pipe-squeezing motion (theme colors only, zero neon glow), `AI Choreo` / `360° Orbit` / `8D Sweep` / `Beat Drift` / manual drag, and genre-aware `Sound Separation` chips.
- **`SettingsScreen.kt` (`[PRO]`):** Master `AI Access` toggle, `Dolby Atmos Synergy`, `Per-App Auto-Profiles`, and live `ON_RESUME`-refreshed `Permissions` rows.
- **`StudioEqTileService.kt` & `StudioAudioService.kt`:** Quick Settings Tile toggling background DSP service ON/OFF with 6 monochrome animated EQ bar frames (`250 ms` while shade is open and audio is active; `0%` CPU when shade is closed).
