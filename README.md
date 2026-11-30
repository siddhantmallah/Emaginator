# Emaginator

A free Android camera and photo editor with no ads and no tracking. It gives you natural, true-to-life colour straight from the camera, plus one-tap enhancement and smart sharpening.

## Features

**Camera**
- **Natural** colour rendering: accurate, slightly warm colour, soft film-like highlight roll-off, open shadows, calmer greens, deeper blues and smooth skin. On Android 13+ the look is previewed live on the GPU, using the same colour table that processes the photo.
- Every shot goes through scene analysis, edge-aware local tone mapping, noise reduction and smart sharpening before it's saved.
- Looks: Natural, Vivid, Portrait, Golden, Nordic, Film, Mono, Noir, Original.
- Simple controls: tap to focus/meter, drag up/down after tapping to set exposure, pinch or zoom chips (0.5× / 1× / 2× / 5× when the phone has them), flash, 3/10 s timer, grid, 4:3 / 16:9 / 1:1 / XPan panoramic frames, scene-enhance toggle.
- The volume keys work as a shutter. Double-tap the viewfinder to flip cameras.
- **Night** and **Portrait** use the phone maker's own night mode and depth blur when the phone offers them to apps (CameraX Extensions). Otherwise Emaginator's own versions are used: a multi-frame night merge with sub-pixel alignment and ghost rejection, and a subject-mask background blur set as a percentage (it has no depth data, so it doesn't pretend to be an f-number). A chip shows which engine is active and switches between them.
- **Pro**: ISO, shutter speed (1/8000 s to 30 s, as far as the camera allows), white balance (presets, plus Kelvin on Android 16+ cameras that support it) and manual focus with focus peaking. Each can be on Auto. A live readout shows what auto-exposure is choosing, and there is a brightness histogram with clipping warnings. Only settings the camera lets apps control are shown.
- **24 MP super-resolution** (Photo mode, tap 12 MP / 24 MP): a quick 6-frame burst is aligned to a fraction of a pixel and merged onto a 1.4x finer grid, recovering detail from natural hand movement; moving objects are down-weighted to avoid ghosts. On phones that let apps read out the full sensor, the same switch shoots true full-resolution instead (Samsung limits apps to 12.5 MP, so the Galaxy S26 Ultra uses super-res).

**Video and Open Gate**
- **Open Gate** (on by default in Video): records the sensor's full 4:3 area instead of cropping it to 16:9, so one take can later become a 16:9, 9:16, 1:1 or 4:5 video. Dashed guides show where the 16:9 and 9:16 frames will fall. Switch it off for ordinary 16:9 video.
- The highest resolution the phone can encode at that shape (shown on screen, e.g. 3840×2880 or 1440×1080), 24/25/30/48/50/60 fps where the camera supports them, sound (optional), pause/resume, torch.
- Stabilisation is off by default, because it crops into the Open Gate frame.
- Video is recorded straight from the camera, without a look; the viewfinder shows it that way too.
- Clips are saved to `Movies/Emaginator`.

**LUTs**
- Import any 3D `.cube` LUT (Resolve / Adobe format, up to 129 points) and use it live in the camera, on photos in the editor (with strength), and on videos when reframing. Export your current colour grade as a `.cube` for other apps.
- Camera-log LUTs work properly: choose the input the LUT was made for and the picture is converted to it first, so ARRI LogC3 / LogC4, RED Log3G10 and Sony S-Log3 LUTs give the intended result instead of a crushed, over-saturated one. The input is guessed from the file name and can be changed with a tap.
- Six original built-in cinema looks: Cine Neutral, Teal & Orange, Bleach Bypass, Print Film, Cool Night, Soft Pastel. Camera makers' own LUT files aren't bundled; download them from the maker and import them.

**Reframe & grade**
- Open from the camera's thumbnail after recording, or from **Reframe & grade** on the home screen for any video. Optionally apply a LUT to the export.
- Pick 16:9, 9:16, 1:1 or 4:5, drag the frame into place, scrub through the clip to check it, and export a new file (the original is untouched). Sound is kept. Uses Media3 Transformer.

**Editor** (photos)
- **Auto → Enhance**: fixes exposure, tone, white balance and colour from a histogram and colour-cast analysis, with a strength slider.
- **Auto → Smart sharpen**: sharpening scaled to how soft the photo is, with noise-aware thresholding and luminance noise reduction.
- **Looks** with an intensity slider and live thumbnails.
- **Adjust**: Exposure, Contrast, Highlights, Shadows, Whites, Blacks, Saturation, Vibrance, Warmth, Tint, Clarity, Sharpness, Noise reduction (colour noise via an edge-aware chroma filter, plus two-scale luminance), Vignette, Grain (smooth, film-like), Fade. Sharpening is halo-limited. Drag precisely, it snaps to zero, double-tap to reset.
- **Crop**: Free, Original, 1:1, 4:5, 3:2, 16:9, 9:16, XPan; straighten ±30°; rotate; flip.
- **Curve**: tone curves (RGB, R, G, B) drawn over the photo's histogram. Tap to add a point, drag to shape, double-tap to remove.
- **Colour**: hue, saturation and luminance for eight colour ranges (red, orange, yellow, green, aqua, blue, purple, magenta). Greys are never touched.
- **Local**: radial, graduated, subject and background masks, each with its own exposure, contrast, highlights, shadows, saturation, warmth, tint and clarity. Drag the handles on the photo; the masked area is tinted while you drag. Masks can be inverted.
- **Copy / paste edits** from one photo to another (each photo keeps its own crop).
- Sliders render a lighter preview while you drag, then the full preview when you let go.
- Hold the photo to compare with the original. Undo/redo (crop shape included). Saves to `Pictures/Emaginator` at full resolution, keeping the original's EXIF (date, camera, lens, location), Display P3 colour and Ultra HDR gain map. Very large photos are saved at the biggest size the phone's app memory allows, and the app says so. Share.
- Shows up as **Edit with** / **Share to** in gallery apps, and as a camera app.

**Design**: frosted-glass UI with real backdrop blur on Android 12+ (tinted glass on older versions), Lucide icons and the Inter typeface.

## Compatibility
- `minSdk 24` (Android 7.0) through `targetSdk 37` (Android 17). Edge-to-edge, predictive back, resizable/large-screen and landscape layouts.
- No native libraries, so 16 KB page-size devices are fine.

## Build
Requirements: JDK 17+ and Android SDK platform 37. Open the folder in Android Studio, or run:

```bash
./gradlew assembleRelease
```

The APK is written to `app/build/outputs/apk/release/app-release.apk`. Release builds are signed with the **debug key** so they install straight away. Add your own `signingConfig` before publishing to a store.

Stack: Kotlin, Jetpack Compose (BOM 2026.09.00), CameraX 1.6 (incl. camera-video), Media3 Transformer 1.11, Haze (glass blur), AGP 9.5 and Gradle 9.8.

## Notes
- **Font**: Apple's SF Pro can't legally be bundled in Android apps, so the app uses **Inter** (SIL OFL), the closest open match, with iOS-style tight tracking.
- **Colour**: the "Natural" look is an original colour rendering inspired by medium-format camera colour. It isn't affiliated with, and doesn't use trademarks of, any camera brand.
- Icons: [Lucide](https://lucide.dev) (ISC licence).

## Code map
| Path | What |
|---|---|
| `imaging/ColorTransform.kt` | Colour science baked into a 33³ 3D LUT (white balance, exposure, roll-off, tone curve, hue-aware colour, mono, fade) |
| `imaging/ImageEngine.kt` | Multi-core pipeline: denoise, smart sharpen, edge-aware local tone (guided filter), LUT, vignette, grain |
| `imaging/AutoEnhance.kt` | Scene analysis → auto corrections and sharpening amount |
| `ui/camera/` | CameraX screen, live GPU look (AGSL), capture → develop → save pipeline, video recording and Open Gate (`VideoControls.kt`) |
| `video/` | Reframe & grade: frame reading, crop geometry, Media3 export with LUT |
| `imaging/CubeLut.kt`, `LogSpaces.kt`, `LutLibrary.kt`, `CinemaLooks.kt` | .cube parsing/writing, camera log + gamut conversion, LUT library, built-in looks |
| `imaging/PixelIO.kt` | Pixel access that keeps the colour space and Ultra HDR gain map |
| `ui/editor/` | Editor state with undo/redo, live re-render, crop overlay |
| `ui/glass/` | Glass surfaces, buttons, precision slider, icons |
