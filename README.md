# Media Compressor (Android)

Pick many images and videos at once and compress them on the phone.

- **Images → WebP**, lossy quality 90, transparency kept, EXIF copied, colour profile kept.
  Same rules as `convert_image_to_webp()`. Images over 16383 px are skipped and left as they are.
- **Videos → MP4** re-encoded with the phone's hardware encoder:
  H.265/HEVC when available (about 40–50% smaller than H.264), otherwise H.264. AAC audio.
  Settings: quality (High / Balanced / Smallest) and max resolution (keep / 1080p / 720p).
  If the compressed video isn't smaller, it is discarded and the original is marked "Already optimal".
- Originals are never deleted. Output goes to `Pictures/MediaCompressor` and `Movies/MediaCompressor`.
- Needs Android 10 or newer. No storage permissions requested.
- You can also select files in Gallery and use **Share → Media Compressor**.

## Camera (v3)

Open it with the **Camera** button or the separate **MC Camera** icon. Captures go to `DCIM/MediaCompressor`.
Everything runs on the phone: the app has no internet permission.

| Mode | What it does |
|---|---|
| **PHOTO** | Highest-quality capture, JPEG 100, highest resolution apps are given. Optional vendor HDR / Night / Auto (the "Standard" button) if Realme offers them to apps. Converted to **WebP q90**. |
| **PORTRAIT** | On-device person segmentation (MediaPipe Selfie Segmentation, bundled 250 KB model) + background blur. Processed at up to 12 MP. Saved as WebP. |
| **VIDEO** | 4K/1080p, optional 60 fps, stabilisation, 10-bit HDR. Re-encoded to **HEVC** at full resolution. |
| **NIGHT** | Records at 24–30 fps (longer exposures), then a **GPU motion-adaptive temporal denoise** + shadow lift runs during the HEVC encode. |
| **🌊 Underwater** | Manual toggle (the GT 7 Pro has no barometer). Measures the colour cast and restores red, on photos and videos. |
| **Dual** | Two cameras at once if the phone allows it (prefers main + periscope, else rear + front). "Dual shot" saves both. Falls back to the main camera with a message if not allowed. |
| **⚙ → Device info** | Report of what the phone exposes to apps: lenses, RAW, max resolutions, concurrent pairs, vendor extensions, encoders, barometer. |

Processing runs one item at a time in the background, so you can keep shooting.
If processing fails, the camera's original file is always saved.

### What's realistic on this phone
Realme's own camera uses private processing that other apps can't use, so its photos will still look better.
Apps usually can't get 8K, RAW at 30 fps, or two rear cameras at once. **Device info** shows exactly what your phone allows.

## Tests

`app/src/test/.../logic/` has 34 JVM unit tests covering bitrate and scaling rules, save decisions,
underwater colour maths, the night-denoise filter (including a noise-reduction simulation and a no-ghosting check)
and portrait mask maths. CI runs them after the APK is uploaded: `./gradlew testReleaseUnitTest`.

## Get the APK without installing anything (GitHub Actions)

1. Create a new **private** repo on GitHub and push this folder to it:
   ```
   git init && git add . && git commit -m "Media Compressor"
   git branch -M main
   git remote add origin https://github.com/<you>/MediaCompressor.git
   git push -u origin main
   ```
2. On GitHub open **Actions → Build APK**. The build takes about 5 minutes.
3. Open the finished run, download **MediaCompressor-apk** (a zip), and unzip it to get `MediaCompressor.apk`.

## Or build with Android Studio

Open this folder in Android Studio (Ladybug or newer). Then use
**Build → Build App Bundle(s) / APK(s) → Build APK(s)**.
From a terminal you can run `gradlew assembleRelease` instead.
The APK is written to `app/build/outputs/apk/release/app-release.apk`.

## Install on ColorOS (OPPO / OnePlus / realme)

1. Copy the APK to the phone and tap it in **Files**.
2. Allow **Install unknown apps** for Files when prompted.
3. ColorOS may run a "security scan" or warn that the app is unknown. Choose **Install anyway**.
   The app is signed with a debug key because it is not from the Play Store.
4. Keep the app open while it compresses. It keeps the screen on, but ColorOS may pause apps that are sent to the background.
   For long video batches you can also set **Settings → Battery → App battery management → Media Compressor → Allow background activity**.
