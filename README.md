# Studio EQ (Android)

**Studio EQ** is a lightweight, low-latency 10-band studio audio equalizer, 3D spatial soundstage processor, and adaptive acoustic DSP engine for Android (**Android 8.0–17+**, `minSdk = 26`, `targetSdk = 36`, optimized for **4 GB+ RAM** devices with `< 30 MB` foreground / `< 15 MB` background footprint).

## Highlights

- **Universal Android Audio DSP Engine:**
  - Native `DynamicsProcessing` HAL pipeline on Android 9+ (`10-band Pre-EQ`, `3-band MBC` with phase-coherent `< 140 Hz` mono sub-bass anchor, `6-band De-Harshed Post-EQ`, `True-Peak Limiter`, and independent `L/R` input gain).
  - Automatic vendor-HAL / Android 8.0–8.1 fallback to native `Equalizer` + `BassBoost` + `Virtualizer` + `LoudnessEnhancer`.
  - Zero-heap `MappedByteBuffer` 10-band biquad lookup engine (`CoreTenBandDspEngine`) and 2-stage centroid LUT banks (`11M DSP`, `EQ LUT`, and `1M Stereo Pre-Layout`).
- **10-Band Graphic EQ & Clamped Preamp:**
  - ISO center bands `31 Hz – 16 kHz` (`-12.0..+12.0 dB`) with real-time spline curve, double-tap band reset, Reset Flat, and instant A/B Bypass.
  - Zero-drop clamped Preamp (`-2.0..0.0 dB`) with slider and quick-step controls (`-2.0 dB`, `-0.6 dB`, `+0.3 dB`, `+0.5 dB`, `Reset Flat 0.0 dB`).
- **Pin-ON ("Build Around It") Enhancers:**
  - `Punch Bass`, `Vocal Clarity`, `High Air`, and `Spk Protect` stay pinned **ON** when enabled by the user—AI never turns them off automatically and instead tunes surrounding EQ, headroom, stereo width, and DSP around them. Turning a toggle **OFF** returns control to AI.
- **Per-Section AI Access & Zero Snap-Back Locks:**
  - Master **AI Access** plus per-section and per-processor AI switches across `Industry & User Presets`, `7 Master DSP Modes`, `Sub-Bass Exciter`, `Multiband Glue & Transient Punch`, `True-Peak Limiter`, `M/S Imager`, `6 Beta DSP Modes`, `3D Spatial Soundstage` (`Binaural HRTF` / `Speaker XTC Wide`), `L/R Channel Balance`, and all **13 `[FLOW]` 360° speaker nodes** with live acoustic focus tracking.
  - Manual edits engage a `Manual Lock` pill with zero snap-back until unlocked.
- **Optional Cloud Sync & Hybrid Gemini Cloud Advisor:**
  - Optional non-blocking **Firebase Firestore** sync (signed in via Google Sign-In / Jetpack Credential Manager) for backing up user presets and settings on `Dispatchers.IO` without ever blocking offline audio startup.
  - Optional **Cloud AI (Gemini API)** toggle with masked Settings API key override (`BuildConfig.GEMINI_API_KEY` fallback, HTTPS-only `2.5s` timeout, and instant `0 ms` fallback to local `MappedByteBuffer` banks).
- **Battery & Privacy Hardening:**
  - Screen-off / idle audio sleep, battery optimization whitelist helper (`PowerManager.isIgnoringBatteryOptimizations`), zero `WAKE_LOCK`, `usesCleartextTraffic="false"`, and zero hardcoded secrets.

## Setup & Secrets

1. Copy `.env.example` to `.env` (or configure secrets in the **AI Studio Secrets** panel) and provide your own `GEMINI_API_KEY` if using the optional Gemini Cloud Advisor. Never commit `.env` or real API keys.
2. Build and run unit tests:
   ```bash
   gradle :app:assembleDebug
   gradle :app:testDebugUnitTest
   ```

## Attribution

Inspired by and respectfully acknowledging the open-source Windows **[Equalizer APO](https://sourceforge.net/projects/equalizerapo/)** project created by **Jonas Thedering**. Studio EQ for Android is an independent Kotlin / Jetpack Compose implementation built on Android native audio effect APIs.
