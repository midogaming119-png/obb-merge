# GTA SA Mod Manager

A Kotlin Android app targeting Android 12+ with a Material 3 interface, Arabic/English UI, light/dark themes, and Android Storage Access Framework access. It does not request broad storage permissions.

## Implemented

- Streamed inspection of selected mod folders and ZIP packages, including ZIP CRC validation, unsafe/duplicate path detection, extension recognition, and dependency hints from available metadata.
- **Estimated Compatibility** results (GREEN / YELLOW / RED) with confirmed, potential, and unknown findings. Static checks cannot guarantee compatibility or predict every runtime crash.
- Copy-based installation into a user-selected folder, preserving relative paths. Existing files are backed up to private app storage before replacement; installed-file ownership is tracked.
- Installed-mod inventory, conflict prevention for tracked paths, rename-based enable/disable when supported by the selected document provider, uninstall with original-file restoration, and retained backup/history records.
- Durable WorkManager operations with ordered, phase-based progress (OBB scan, mod read, write, verification), a foreground notification, and pause/resume at streaming checkpoints; installs and OBB output continue if the app leaves the foreground.
- Heuristic routing for CLEO, AML/native, Mod Loader, and OBB assets. Mixed packages require an explicit file group; CLEO files are excluded from OBB output. ZIP input is streamed to private temporary storage before installation/building.
- 32-bit/64-bit evidence from Android ABI folder names and ELF/PE headers, plus optional validated `old/path -> new/path` mappings and ETC/PVR/DXT filename presets for `.rename.dat` texture variants.
- OBB replacement/addition preview and creation of new, uniquely named `main` and `patch` archives. Source OBBs are never overwritten; output archives are reopened and verified.
- Material 3 dashboard, scanner, install flow, installed mods, OBB manager, backup/history view, and settings.
- GitHub Actions debug APK artifact; optional signed release build using repository secrets.

## Limitations

- Installation copies to a folder explicitly chosen by the user; it does not bypass Android storage restrictions or automatically modify a game's protected data folder. Choose a destination suitable for the mod's method, such as a configured Mod Loader or AML directory.
- IMG contents and DFF/TXD/COL, DAT/IDE/IPL, audio, animation, CLEO, AML, and native plugin internals are not parsed or executed. Handlers classify formats and describe their requirements, but do not claim to validate game-level semantics.
- CLEO/AML dependencies, game version (including GTA SA Android 2.10 Unprotected), and conflicts can only be inferred when information is present in scanned file paths/metadata or tracked installs. Unsupported and unknown cases are reported as uncertain.
- Install-method and ABI detection are estimates based on names, extensions, folder paths, and binary headers; they do not prove that a mod targets the game version or device ABI. Pause takes effect at the next streaming checkpoint.
- ETC/PVR/DXT presets only rename filenames such as `file.rename.dat` to `file.pvr.dat`; they do not convert texture data or detect whether the device's CPU/GPU supports that encoding. Use a preset only for files already encoded for the selected format.
- ZIP files selected as the mod package are inspected and their entries are installed. ZIP files nested inside a selected folder are copied as files rather than recursively extracted.
- OBB files are streamed and re-compressed using standard ZIP streams. Original compression metadata is not fully preserved, ZIP64 output is not supported, and the game may reject a rebuilt archive even when its ZIP structure verifies. Keep independent backups and test outputs before use.
- Backups are retained in private app storage and are not automatically exported; manually export them before uninstalling the app if they must survive app removal.

## Build

Requires JDK 17, Android SDK Platform 35, and Gradle 8.9:

```sh
gradle --no-daemon assembleDebug
```

The APK is at `app/build/outputs/apk/debug/app-debug.apk`. GitHub Actions builds and uploads the debug APK. To enable the optional signed release build, configure these repository secrets: `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD`. Signing credentials are never stored in source.

Do not upload game files, OBBs, or mod packages to this repository.
