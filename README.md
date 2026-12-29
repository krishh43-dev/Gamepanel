# Advance Game Space (Android app)

Companion APK for the **Krish Advance Game Mode** KernelSU/Magisk module (`monster_mode`).

## Features
- **Main screen**: the module WebUI (same as KernelSU WebUI), works inside the app.
- **Games**: list from `games.tsv`, tap to launch. Not-installed games are marked.
- **Floating panel**: when a game is in front, a thin strip appears on the right edge.
  - Swipe left (or tap) on the strip to open the panel.
  - Swipe right on the panel to close it.
  - Panel shows live FPS, CPU %, GPU % graphs.
  - Buttons: Game mode ON/OFF, DND ON/OFF, RAM clean, Close.
- Strip and panel are removed as soon as the game leaves focus.
- **Update**: checks the latest GitHub Release. `.apk` asset installs in-app; `.zip` asset (module) downloads to Downloads.

## Requirements
- Rooted device (KernelSU / Magisk / APatch) with `monster_mode` module installed.
- "Display over other apps" permission (App info > ⋮ > Allow restricted settings first on sideloaded apps).
- Notification permission (Android 13+).

## Build
GitHub Actions builds the debug APK on every push (`.github/workflows/build.yml`), artifact `app-debug`.

## Releasing an update
1. Bump `versionName` in `app/build.gradle.kts` (e.g. `1.0.1`).
2. Create a GitHub Release with tag `v1.0.1`.
3. Attach the built APK (renamed to end with `.apk`) and optionally `module.zip`.
4. Users press **Update** inside the app.

## Notes
- Device spoofing is intentionally not included in this app.
- FPS is read from SurfaceFlinger frame timestamps. Games using unusual render paths may show `-`.
- GPU load uses Qualcomm `kgsl` `gpubusy`. On other SoCs GPU shows `-`.
