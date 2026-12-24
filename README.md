# ViAR

Offline Android AR application (`com.viren.offlinearviewer`, display name **ViAR**).

- **Zero network permissions:** `INTERNET` and `ACCESS_NETWORK_STATE` are explicitly stripped at manifest merge time (`tools:node="remove"`).
- **Preloaded assets:** Images and videos live uncompressed inside `app/src/main/assets/` and stream directly via `AssetFileDescriptor` with zero first-run extraction delay.
- **AR engine:** Google ARCore Augmented Images (`com.google.ar:core:1.58.0`) + OpenGL ES 3.0 video plane renderer. No license key required.
- **QR engine:** Bundled Google ML Kit Barcode Scanning (`com.google.mlkit:barcode-scanning:17.3.0`) — TFLite models are packaged inside the APK and run offline.
- **Launcher icon:** Generated from `../ui components/icon 3.png` (adaptive + monochrome themed icon, legacy `mdpi`–`xxxhdpi` square & round icons, and 512×512 Play Store icon at `app/ic_launcher-playstore.png`).

## Adding More Offline AR Experiences

1. Place your target image (`.png`/`.jpg`) in `app/src/main/assets/targets/`.
2. Place your H.264 `.mp4` video in `app/src/main/assets/videos/`.
3. Register the pair in `app/src/main/assets/experiences.json`:

```json
{
  "experiences": [
    {
      "id": "demo_1",
      "title": "Sample Experience 1",
      "qrCode": "OFFLINE-AR:demo_1",
      "imageAsset": "targets/image_1.png",
      "videoAsset": "videos/video_1.mp4",
      "loop": true,
      "transparentSideBySide": false
    }
  ]
}
```

- `physicalWidthMeters` is optional — omit it (recommended) so ARCore automatically estimates the target image's actual size across screens and prints of any scale. Only set it when targeting a single fixed, physically measured print (e.g. `"physicalWidthMeters": 0.15`).
- Set `"transparentSideBySide": true` for side-by-side alpha-masked videos (left half RGB, right half alpha mask).
- Generate a QR code containing either `"qrCode"` (e.g. `OFFLINE-AR:demo_1`), the `"id"` (`demo_1`), or any URL containing `?id=demo_1` to use **QR Mode**.

## Modes

- **All Targets (default):** Point the camera directly at any registered target image (e.g. `image_1.png` on a screen or printed) to play its video anchored onto the image immediately.
- **QR Mode:** Scan a mapped QR code offline to lock onto that specific experience, then point the camera at its target image. Tap **Clear** or switch back to **All Targets** anytime.

## Release Signing & Deployment

Release builds use R8 code shrinking/obfuscation, resource shrinking, and APK Signature Scheme v1/v2/v3.

- Signing credentials are loaded from `keystore.properties` (gitignored) or environment variables:
  `VIAR_KEYSTORE_PATH`, `VIAR_KEYSTORE_PASSWORD`, `VIAR_KEY_ALIAS`, `VIAR_KEY_PASSWORD`.
- **Important:** Back up `keystore/viar-release.jks` and `keystore.properties` somewhere safe and **never commit them to git**. If you lose your upload keystore, you cannot publish updates to an existing app listing signed with it.

## Build Commands

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"

# Signed release APK (direct sideload / distribution)
.\gradlew.bat assembleRelease

# Signed release AAB (Google Play Store upload)
.\gradlew.bat bundleRelease

# Release lint checks
.\gradlew.bat lintRelease
```

### Pre-built Ready-to-Serve Artifacts

- `..\release\ViAR-v1.0.0.apk` — signed release APK (arm64-v8a & armeabi-v7a)
- `..\release\ViAR-v1.0.0.aab` — signed Android App Bundle for Google Play
- `..\release\ViAR-playstore-icon-512.png` — 512×512 Play Store listing icon
- `..\release\SHA256SUMS.txt` — SHA-256 checksums for verification

### Install on Connected Device

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" install -r ..\release\ViAR-v1.0.0.apk
```
*(If a debug-signed build of `com.viren.offlinearviewer` is already installed on the device, uninstall it first with `adb uninstall com.viren.offlinearviewer`.)*
