# Studio EQ

**Studio EQ** is a 100% local, offline Android audio mastering & spatial DSP studio built with Kotlin and Jetpack Compose (`minSdk 26`, `targetSdk 36`, `< 25 MB` Java heap). It runs entirely on-device with **no internet permission, no cloud calls, no accounts, and no telemetry**.

---

## Download & Install

1. Open the **[Releases](../../releases)** page of this repository.
2. Download the latest `StudioEQ-release.apk` (or `StudioEQ-debug.apk`).
3. On your Android device (Android 8.0 / API 26 or newer), open the downloaded APK and allow installation from your browser or file manager if prompted.
4. Launch **Studio EQ** and start playing audio in any music, podcast, or video app — **Song IQ Auto-EQ** adapts 100% locally via real-time FFT spectrum, BPM/onset detection, and Per-App Auto Profiles.

---

## Core Features (100% Local Offline)

- **Multi-Mode Hardware Equalizer:**
  - **10-Band ISO Graphic EQ** (`31 Hz – 16 kHz`), **15-Band Precision EQ**, and **10-Band Parametric EQ (PEQ)** with live Frequency, Gain, Q, and Filter Type editing (`LOW_SHELF`, `PEAKING`, `HIGH_SHELF`).
  - Zero-volume-dip loudness matching, true Clipping Guard, and Loudness-Matched Bypass comparison.
- **Full Mastering DSP Chain (`DynamicsProcessing` on Android 9+ with Legacy Fallback):**
  - **4-Band Multiband Compressor (MBC)** (`160 / 600 / 3500 / 16000 Hz`) with Industry Rack controls (`[M/S] Stereo Imager`, `Sub-Bass Exciter`, `Multiband Glue & Transient Punch`, `True-Peak Limiter`).
  - **8-Band Independent L/R Post-EQ** powering **6-Zone Spatial Stem Separation** (`Sub-Bass / 808`, `Kick Punch`, `Mud Carve`, `Lead Vocals`, `Melody / Guitars`, `Air / Percussion`) with **Natural (`0.75x`)**, **Studio (`1.00x`)**, and **Ultra (`1.30x`)** strength modes.
- **Interactive 13-Node `[FLOW]` Speaker Map:**
  - Real-time matte spatial canvas with draggable `MASTER` and 12 surround nodes (`FL, FR, C, L, R, SL, SR, RL, RR, SUB, TOP, REAR`), pipe-squeezing motion physics, live orbit modes (`AI Smart`, `360° Orbit`, `Figure-8`, `Audio Drift`, `Static Center`), and per-node manual locking.
- **236 Built-In Presets + Self-Improving Local AI:**
  - **236 curated presets** (25 Studio/Master/1M-Stereo presets + 211 World Genre presets) plus custom User Presets and Equalizer APO `.txt` import/export.
  - On-device **4-Stage Song IQ Engine**, **1B Unified Sound Manifold**, **100M Device Calibration**, **100M Genre & Pahari Folk Manifolds**, and **Self-Improving Acoustic Critic** that learns per-device taste residuals and 5-stem separation weights completely offline.
  - Granular **AI Access** switches for every EQ/DSP/Spatial/FLOW section and each Industry Rack processor, independent manual locks, and **Pin-ON** enhancer locks.
- **Dolby Atmos Auto-Synergy & Bluetooth Low-Latency Protection:**
  - Automatically detects system Dolby Atmos and applies cooperative `±3.5 dB` headroom caps so the two engines complement each other cleanly without harshness.
  - Bluetooth A2DP low-latency protection (`220 ms` flow dispatch throttle, `350 ms` short-video/Reels track debounce, and zero-jitter video sync) prevents audio-video drift and buffer underruns.

---

## Build from Source

### Prerequisites
- **JDK 21** (Temurin / OpenJDK 21)
- **Android SDK** (`compileSdk 36.1`, `minSdk 26`, `targetSdk 36`)

### Setup & Build Steps

1. **Clone the repository:**
   ```bash
   git clone <your-repo-url>
   cd StudioEQ
   ```

2. **Prepare local signing keystores (`debug.keystore` and `my-upload-key.jks`):**
   Generate the local debug and release keystores with `keytool` if not already present (or decode `debug.keystore.base64` via `base64 -d debug.keystore.base64 > debug.keystore`):
   ```bash
   keytool -genkeypair -v -keystore debug.keystore -storepass android -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US"
   keytool -genkeypair -v -keystore my-upload-key.jks -storepass android -alias upload -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Studio EQ,O=StudioEQ,C=US"
   ```

3. **Create `.env` (placeholder only — no API key needed):**
   ```bash
   cp .env.example .env
   ```
   > Studio EQ is **100% local offline** and never makes network or Gemini API requests. `.env` is only read by the Secrets Gradle Plugin during Gradle configuration.

4. **Build APKs and run unit tests:**
   - **macOS / Linux:**
     ```bash
     chmod +x ./gradlew
     STORE_PASSWORD=android KEY_PASSWORD=android ./gradlew :app:assembleDebug :app:assembleRelease
     ./gradlew :app:testDebugUnitTest
     ```
   - **Windows (Command Prompt / PowerShell):**
     ```bat
     set STORE_PASSWORD=android
     set KEY_PASSWORD=android
     gradlew.bat :app:assembleDebug :app:assembleRelease
     gradlew.bat :app:testDebugUnitTest
     ```

5. **Locate built APKs:**
   - Release APK: `app/build/outputs/apk/release/app-release.apk`
   - Debug APK: `app/build/outputs/apk/debug/app-debug.apk`

---

## Privacy & Permissions

Studio EQ intentionally omits `INTERNET`, `WAKE_LOCK`, and `RECEIVE_BOOT_COMPLETED` from `AndroidManifest.xml`. All EQ profiles, song caches, user presets, and acoustic critic weights remain stored strictly in private on-device app storage.

---

## Attribution & License

- Preset import/export supports the standard **Equalizer APO** `.txt` filter format (thanks to the [Equalizer APO](https://sourceforge.net/projects/equalizerapo/) project for defining the open text interchange format).
- Licensed under the **[MIT License](LICENSE)** — Copyright (c) 2026 Studio EQ.
