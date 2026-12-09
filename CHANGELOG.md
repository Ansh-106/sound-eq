# Changelog

All notable changes to **Studio EQ** are documented in this file.

## [v1.0.0] — 2026-12-09

### Highlights
- **100% Local Offline Android DSP Studio (`minSdk 26` / `targetSdk 36`):** Zero internet permission, zero cloud calls, zero analytics or telemetry, and `< 25 MB` Java heap footprint.
- **Full Hardware Mastering Chain (`DynamicsProcessing` on Android 9+ with Automatic Legacy Fallback):**
  - **10-Band ISO Graphic EQ**, **15-Band Precision EQ**, and **10-Band Parametric EQ (PEQ)** with live Frequency, Gain, Q, and Filter Type editing.
  - **4-Band Multiband Compressor (MBC)** (`160 / 600 / 3500 / 16000 Hz`) + **True-Peak Limiter** with zero-volume-dip loudness matching and Clipping Guard.
  - **8-Band Independent L/R Post-EQ** powering **6-Zone Spatial Stem Separation** (`Sub-Bass/808`, `Kick Punch`, `Mud Carve`, `Lead Vocals`, `Melody/Guitars`, `Air/Percussion`) with selectable **Natural (`0.75x`)**, **Studio (`1.00x`)**, and **Ultra (`1.30x`)** strength controls.
- **Interactive 13-Node `[FLOW]` Speaker Map:**
  - Drag `MASTER` or any of the 12 surround nodes (`FL, FR, C, L, R, SL, SR, RL, RR, SUB, TOP, REAR`) with real-time pipe-squeezing motion, live orbit patterns (`AI Smart`, `360° Orbit`, `Figure-8`, `Audio Drift`, `Static Center`), and per-node manual locking.
- **236 Built-In Industry & World Presets + Self-Improving Local AI:**
  - 25 flagship Studio/Master/1M-Stereo presets + 211 World Genre presets + custom User Presets with Equalizer APO `.txt` import/export.
  - On-device **4-Stage Song IQ Engine**, **1B Unified Sound Manifold**, **100M Device Calibration**, **100M Genre & Pahari Folk Manifolds**, and **Self-Improving Acoustic Critic** that learns per-device taste residuals and 5-stem separation weights offline.
  - Granular **AI Access** switches for every console section and Industry Rack processor, independent manual locks, and Pin-ON enhancer guarantees.
- **Dolby Atmos Auto-Synergy & Bluetooth Low-Latency Protection:**
  - Automatically detects system Dolby Atmos state and applies cooperative `±3.5 dB` headroom caps to prevent double-processing artifacts.
  - Bluetooth A2DP low-latency protection (`220 ms` flow dispatch throttle, `350 ms` short-video/Reels debounce, and zero-jitter video sync) keeps audio and video tightly aligned without dropouts.
- **Public Release Infrastructure:**
  - Automated GitHub Actions APK build & release workflow (`.github/workflows/build-apk.yml`), cross-platform Gradle wrappers (`gradlew` & `gradlew.bat`), MIT `LICENSE`, updated `README.md`, and `ARCHITECTURE.md`.
