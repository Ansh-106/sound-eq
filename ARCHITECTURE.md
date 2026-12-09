# Studio EQ — Architecture

Studio EQ is a **100% local, offline** Android DSP & spatial mastering application engineered for `< 25 MB` Java heap usage, zero-allocation hot paths, and glitch-free Bluetooth A2DP & Dolby Atmos Synergy playback (`minSdk = 26`, `compileSdk = 36.1`, `targetSdk = 36`).

---

## System Layers

### 1. Audio Runtime, Service & Pipeline (`com.example.audio`)
- **`StudioAudioRuntime.kt`:** Process-wide singleton holding live audio session bindings, connected output device metadata (`Phone Speaker`, `Bluetooth Speaker`, `Bluetooth Headphones`, `Wired Headphones`, `USB DAC`), Dolby Atmos detection state, `HardwareDspController`, `InstrumentPositionDecoder`, and `StateFlow` telemetry streams.
- **`StudioAudioService.kt`:** Foreground audio service managing global/session DSP attachment, background Dolby Atmos polling off the main thread, 12.5 Hz `[FLOW]` spatial orbit choreography with quiet-passage hold (`QUIET_PASSAGE_HOLD_MS`), and Quick Settings tile sync (`StudioEqTileService.kt`).
- **`StudioEqPipeline.kt`:** Single synchronized Layer-3 DSP dispatch lock preventing full profile updates and live `[FLOW]` ticks from racing. Enforces Bluetooth A2DP `220 ms` flow throttling while immediately dispatching structural changes (spatial mode, 6-zone separation toggle/mode/strength, AI Access state, or large manual `MASTER` jumps).
- **`AudioTelemetryMonitor.kt`:** Zero-allocation Android `Visualizer` FFT capture (30 FPS foreground / ~4 Hz background) feeding 7-band perceptual energy, 15-band RTA visualization, live BPM/onset tracking, and real-time 5-stem instrument decoding. Includes backward wall-clock jump protection and Bluetooth zero-jitter video sync clearing.
- **`StudioMediaNotificationListener.kt`:** Optional system media-session listener for track title/artist/package detection (YouTube, YouTube Music, Spotify, local players) with `350 ms` Bluetooth short-video/Reels debounce.

### 2. Local Offline DSP & AI Engines (`com.example.dsp`)
- **`HardwareDspController.kt`:**
  - **Android 9+ (API 28+):** `DynamicsProcessing` mastering chain comprising:
    1. **Input Gain Stage** (Constant-Power L/R Balance + Clipping Guard headroom)
    2. **Pre-EQ** (10-Band ISO / 15-Band Precision / 10-Band PEQ projection)
    3. **4-Band Multiband Compressor (MBC)** (`160 / 600 / 3500 / 16000 Hz`)
    4. **8-Band Independent L/R Post-EQ** (`120 / 220 / 360 / 1100 / 2800 / 5500 / 10000 / 20000 Hz`) executing **6-Zone Spatial Stem Separation** (`Sub-Bass/808`, `Kick Punch`, `Mud Carve`, `Lead Vocals`, `Melody/Guitars`, `Air/Percussion`) with mono-locked sub & vocal anchors (`L == R`) and smooth motion slewing.
    5. **True-Peak Limiter** (`-2.0` to `-0.1 dBTP`).
  - **Android 8 (API 26–27) / OEM Fallback:** Automatic fallback to legacy `Equalizer`, `BassBoost`, and `Virtualizer`.
  - **Dolby Atmos Auto-Synergy:** Cooperative `±3.5 dB` EQ/PEQ caps and restrained spatial/exciter scaling when system Dolby Atmos is active.
- **`InstrumentPositionDecoder.kt`:** Zero-allocation FFT harmonic/transient 5-stem classifier (`SUB_BASS_808`, `BASS_DRUM_KICK`, `LEAD_VOCALS`, `MELODY_GUITARS_SYNTH`, `AIR_PERCUSSION`) driving real-time 6-Zone Post-EQ separation.
- **`SongIqEngine.kt`:** 4-Stage local AI arbitration engine combining `CentroidBankEngine`, `AbsoluteSoundManifold1B`, `AllGenreMusicManifold100M`, `PahariMusicManifold100M`, `PhoneSpeakerManifold5M`, `DeviceCalibrationEngine`, `Master360MotionEngine`, and `PresetLibraryAiIntelligence`. Honors all 19 granular **AI Access** switches, independent Industry Rack processor locks, per-band EQ/PEQ locks, `[FLOW]` node locks, and Pin-ON enhancers.
- **`PresetLibraryAiIntelligence.kt`:** Indexes and scores all **236 Built-In Industry & World Presets** (25 flagship + 211 World Genres) plus User Presets with 14 Earth song types, 8 real-time musical sections, anti-thrashing hysteresis, and beat-synced ramp durations.
- **`SelfImprovingAcousticCritic.kt`:** Closed-loop local acoustic critic evaluating harshness, mud, headroom, and stem clarity to refine per-device taste residuals and 5-stem separation weights bounded strictly within `[0.85f..1.25f]`.
- **`DeviceMediaAgent.kt`:** Deterministic hardware output classifier with speaker-first priority rules and strict word-boundary car-audio token matching.

### 3. State Management & Local Storage (`com.example.viewmodel`, `com.example.data`, `com.example.model`)
- **`StudioEqViewModel.kt`:** Central MVVM coordinator exposing immutable `StateFlow<StudioUiState>`, debounced persistence, Equalizer APO `.txt` import/export, 100M device search, and zero-leak coroutine lifecycles.
- **`StudioStorageRepository.kt`:** Atomic file-backed JSON storage inside private app storage for profiles, user presets, cached song profiles (including 6-zone separation mode & strength), and compact per-device taste residuals + critic-trained separation weights.

### 4. Jetpack Compose Material 3 UI (`com.example.ui`, `com.example.ui.components`, `com.example.ui.theme`)
- **Matte Hardware Aesthetic (`StudioTheme`):** Strictly matte color tokens with zero neon glow/blur and full `Compact` / `Medium` / `Expanded` adaptive layouts (portrait `NavigationBar`, landscape/tablet `NavigationRail`).
- **Four Primary Console Screens:**
  1. **`EqConsoleScreen.kt`:** Live 15-band RTA spectrum overlay, 10-Band / 15-Band / 10-Band PEQ editors, Preamp/Headroom, Enhancers (with Pin-ON), and 100M Device Type calibration.
  2. **`DspStudioScreen.kt`:** 236 Industry & World Presets + User Presets (`ReorderablePresetsGrid.kt`), 100M Device Auto-Search (`DeviceSearch100MSection.kt`), Master DSP, Industry Rack (4 independent processors), Beta DSP, and 360° Spatial Engine.
  3. **`FlowSpeakerMapScreen.kt`:** Interactive 13-node `[FLOW]` canvas (`InteractiveSpeakerMapCanvas.kt`), 6-Zone Spatial Stem Separation controls (`Natural` / `Studio` / `Ultra`), Orbit Choreography, and Channel Matrix with 30 FPS telemetry isolated strictly in leaf composables.
  4. **`SettingsScreen.kt`:** Global & per-section AI Access matrix, Dolby Atmos Auto-Synergy diagnostics (`AudioEngineDiagnosticCard.kt`), Equalizer APO import/export, and Acoustic Critic controls.
