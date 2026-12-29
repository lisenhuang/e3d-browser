# E3D Browser

Browse the web with depth on **[Apple Vision Pro](#apple-vision-pro)** or **[Meta Quest 3](#meta-quest-3)**. E3D converts eligible 2D photos and inline video where they appear on the page. Text, links and browser controls stay on the window plane. Depth estimation runs on the headset.

## Apple Vision Pro

[Open the visionOS project](visionOS/E3D.xcodeproj) in Xcode. This is a standalone SwiftUI and WebKit browser with a Safari-style address field, tabs, favourites, bookmarks, history, sharing and Find on Page. E3D keeps its own browsing data, separate from Safari.

![The E3D start page in the Apple Vision Pro simulator, showing the address field, favourites and Mars sample.](docs/visionos-start.jpg)

### Try it

1. Open `visionOS/E3D.xcodeproj`, choose the **E3D** scheme and select an Apple Vision Pro simulator running visionOS 26 or later. Press **⌘R**. For a physical Vision Pro, choose your signing team and device in Xcode.
2. On the start page, select **Two views of Mars**. The bundled article pairs a Curiosity photograph with a six-second pan over a Perseverance landing photograph. It works offline. Use **Pause** and **Play** below the video.
3. Select **3D** in the toolbar to adjust depth or switch back to the original flat page. Open **+** for a new tab, or press **⌘L** to enter a web address or Google search.
4. Use **…** to bookmark a page, find text or reopen the sample. The sidebar button opens bookmarks and history. E3D stores up to 200 recent pages locally.

![A photo and a playing video embedded in the Mars article in the Apple Vision Pro simulator.](docs/visionos-mars.jpg)

### How it works

![Two tabs open in the Vision Pro simulator with the 3D depth slider and two active items.](docs/visionos-controls.jpg)

An isolated script finds visible HTML images and playing video. WebKit supplies still image crops, and a canvas samples frames where the page permits it. Apple's Core ML conversion of Depth Anything V2 Small estimates relative depth. Each image is mapped onto a 65 × 49 vertex mesh in RealityKit. The mesh perimeter stays on the page as the interior moves towards the viewer. Video colour refreshes separately from depth prediction.

- Up to four visible media elements, including one playing video, can have depth at once. The minimum visible area is 64 × 48 CSS pixels. The browser clears overlays during movement and rechecks after scrolling or resizing.
- Protected streams, cross-origin videos that block canvas access, embedded frames, canvas players and CSS backgrounds stay flat. Complex styling, rapid motion and thin edges can produce imperfect depth or alignment.
- E3D processes captured pixels locally. Websites and search services still receive normal browsing requests.

### Simulator checks

The offline sample passed the following checks on the visionOS 26.0 simulator. The Debug simulator build supports `-verify` as a launch argument in **Product → Scheme → Edit Scheme → Run → Arguments**. It opens the offline sample and checks address parsing, tabs, two non-flat depth maps, video updates, the 3D switch and pause/resume. Look for `E3D verification complete` in the console.

To inspect placement, run with `-mars -depth-maps` in a Debug simulator build. This diagnostic uses the estimated grids as the mesh textures. Lighter pixels are closer to the viewer. Check that the rectangles fit the two media elements and leave the captions and playback button clear.

![Depth diagnostic in the simulator with a separate map on the rock photograph and rover video.](docs/visionos-depth.jpg)

The screenshots are single views from the Apple Vision Pro simulator. Perceived depth, comfort and sustained performance still need testing on a physical headset.

## Meta Quest 3

Open a website in a resizable Horizon OS window and its eligible photos, small thumbnails and videos gain depth where the site placed them. You can read the article, follow a link or play a video with the page’s own controls. There is no immersive launch or fullscreen step.

The browser has a familiar tab strip and address bar, web search, bookmarks, history, find in page and a system keyboard. It is an independent Android System WebView browser with its own interface and local browsing profile. Meta account sync, Meta Browser extensions and WebXR sessions are outside this preview.

![An article open in E3D Browser with two photos, an inline video and a small thumbnail. Android emulator screenshot.](docs/inline-media.webp)

### Install on Quest 3

1. Download `E3D-Browser.apk` from the [preview release](https://github.com/lisenhuang/e3d-browser/releases/tag/v0.2.0-alpha.2). A developer-enabled Quest 3 and ADB are required for sideloading.
2. Run `adb install -r E3D-Browser.apk`. Open **E3D Browser** from **Unknown Sources** in the app library.
3. Open **⋯ → Inline media sample**, then press play on the right-hand video. Check the two pictures, the small rover thumbnail and the playing video while the tab bar and captions stay aligned. The example works offline.
4. Enter any HTTP or HTTPS address to browse. Open **⋯ → Window 3D** to see the browser-wide setting. **On** means E3D Browser has configured its stereo surface. Select it to turn the effect off or on. The overlapping-rectangles button beside the address bar also toggles it.

Window 3D is enabled by default when the device exposes **Horizon OS SDK 207 or later**. The setting applies across tabs to eligible media on ordinary websites. E3D Browser uses the native Horizon OS window API independently of experimental flags in Meta Quest Browser. Other devices can browse in 2D. The SDK number refers to Meta’s OS API, independent of the Android API level. This preview uses debug signing. Builds with different signing certificates cannot update each other in place. Uninstalling an earlier preview removes its local browsing data.

### What gets depth

| Page content | Behaviour |
| --- | --- |
| HTML images, including linked images and thumbnails | Multiple visible images can gain depth simultaneously. Each gets a depth map of its own. |
| Inline HTML video | Playback continues in the page. The browser refreshes the colour frames and updates estimated depth asynchronously. |
| Headings, captions, links and the browser toolbar | The regular WebView and Android controls remain at window depth and handle input. |
| Protected video, cross-origin frame interiors, canvas players and CSS backgrounds | Outside automatic conversion. Website and WebView playback support varies. |

The detector considers up to 32 visible media rectangles, each at least 12 CSS pixels wide and high. It can examine borderless, same-origin frames. A visibility grid approximates overlapping content. Complex masks, transformed elements and site-specific video controls can produce imperfect boundaries. The overlay clears on scroll and resize and resumes after it locates the media again.

### How the window produces stereo

The WebView renders the original page. A geometry-only script locates visible media. Android PixelCopy samples the browser window, and a bundled, quantized Depth Anything V2 Small model estimates relative depth for each crop at 224 × 168 on an ONNX Runtime worker. The app caches depth for still images and refreshes it for playing videos. Conversion runs on the device.

OpenGL ES generates horizontally displaced left and right views on a transparent surface over the page. Pixels outside the media pass through to the original WebView. Horizon OS splits the surface buffer between the eyes and places it in the regular app window. Fine edges can stretch and scene cuts can briefly retain depth from a previous frame. [Meta’s stereo surface composition guide](https://developers.meta.com/vr/documentation/android-apps/stereo-surface-composition/)

### Verification

The arm64 APK was built and exercised on an Android emulator. In the bundled article, both photographs, the thumbnail and the playing video had distinct left and right pixels at the same time. Consecutive video frames changed. The sampled heading and caption differed by less than 0.01 of 255 intensity levels on average between eyes. An external HTTPS page opened in another tab and was saved to bookmarks.

The image above is the ordinary window. The capture below shows the two packed views in a developer diagnostic on the emulator. Physical Quest 3 eye routing, coexistence with other Horizon windows, perceived depth, comfort and sustained frame rate still need headset testing.

![Diagnostic capture showing both eye images for the same article while the video plays.](docs/eye-buffer.webp)

### Build and inspect

Use JDK 17, Android SDK Platform 36 and Build Tools 35.0.0. Set `ANDROID_HOME` or configure the SDK location in Android Studio.

```sh
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -a android.intent.action.MAIN -n app.stereoshift.quest/.BrowserActivity
```

To inspect the packed buffer on a non-Meta arm64 Android emulator with a debug build, force-stop the app and start the diagnostic. Open the sample from the browser menu and enable inline 3D if it was previously switched off.

```sh
adb shell am force-stop app.stereoshift.quest
adb shell am start -a android.intent.action.MAIN -n app.stereoshift.quest/.BrowserActivity --ez e3d.test.packed true
```

GitHub Actions builds each revision and attaches an APK and SHA-256 checksum to tagged previews. The Android application ID is retained for update compatibility. The [third-party notices](notices/README.md) credit the model, runtime and sample media.
