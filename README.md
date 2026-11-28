# StereoShift Browser

StereoShift Browser is a standalone Android browser prototype for Meta Quest 3. Open an HTTPS website, point at the browser panel with a Touch controller, and turn a web photo or video into a stereoscopic view as you browse. A local depth model and an OpenXR renderer generate both eye views on the headset.

![StereoShift Browser running in an Android XR emulator](docs/browser-panel.webp)

## Try it

1. Download the APK from the [preview release](https://github.com/lisenhuang/stereoshift-quest-browser/releases/tag/v0.1.0-alpha.2). Install the arm64 debug APK on a developer-enabled headset using `adb install -r StereoShift-Quest-Browser.apk`. Open **StereoShift Browser** from Unknown Sources.
2. Choose **Open photo** or **Play motion study** on the start page. Both samples are bundled and work offline. Use the address field to open an HTTPS site or search with DuckDuckGo.
3. If the sample video is paused, use its play control. Select the **Flat** button once for **Media 3D**, again for **Page 3D**, and again to return to flat viewing. The toolbar stays at screen depth. A small status label reports when the first depth map is ready.
4. Point either Touch controller and press its index trigger to click. Use the thumbstick to scroll. The address field and supported webpage text fields open a keyboard inside the panel.

### Viewing modes

| Mode | What gets depth |
| --- | --- |
| Flat | The browser displays one flat page. |
| Media 3D | The largest visible top-level image or video gets depth. Text and controls outside that rectangle stay flat. |
| Page 3D | The model interprets the visible web viewport as one picture. This includes sites using canvases and embeds where the underlying, unprotected pixels are composited into the panel. |

The flat Android emulator path displays an SBS preview for inspecting both eye images on a monitor. On Quest, each eye receives its own world-anchored OpenXR quad.

## Build from source

Use JDK 17, Android SDK Platform 36, NDK 27.2.12479018 and CMake 3.22.1. Android Studio can install the SDK components. Point `ANDROID_HOME` or an untracked `local.properties` at the SDK.

```sh
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n app.stereoshift.quest/.BrowserActivity
```

GitHub Actions also builds a debug APK from the checked-in Gradle wrapper. The model is included in the repository. A fresh build downloads the Android dependencies. Inference works offline after installation.

## How the browser works

Android System WebView renders into a 1280 × 800 virtual display backed by a GPU texture. A single browser session supplies navigation, video playback and ordinary web controls. The app samples the visible panel directly, so the page never needs to send its source video to a conversion service.

For the active region, OpenGL ES downsamples the live color texture to 224 × 168. The quantized Depth Anything V2 Small model estimates relative depth on a two-thread ONNX Runtime CPU worker. The GPU uses that estimate to shift pixels horizontally for each eye. Playback and head tracking continue while the next map is being calculated. Only one inference runs at a time. The OpenXR compositor positions the two eye-specific layers in the same physical location.

## Verification

The arm64 APK was built locally and the Android preview was exercised with an emulator. The in-panel keyboard entered a URL, the browser loaded an external HTTPS page, and both bundled samples produced different left- and right-eye pixels. The video also changed between consecutive frames. A separate Android XR emulator entered a focused OpenXR session and displayed the world-anchored browser panel. The screenshots show emulator output.

![Left and right views of the same photo in Media 3D](docs/stereo-preview.webp)

CI builds debug APKs and publishes tagged previews with a SHA-256 checksum. Preview builds from separate CI runs can use different debug signing certificates. If Android reports a signature mismatch when updating, uninstalling the old preview removes its browsing data.

## Prototype scope

- The prototype targets Quest 3 with Touch controllers. It requires an installed Android System WebView. It has a single tab, an in-panel keyboard and offline photo and video samples.
- Navigation supports HTTPS. Sites control their own login, playback and embedding requirements. Protected video surfaces can appear black. Cross-origin frames and canvas-based players are outside the automatic media detector.
- Depth quality and inference speed depend on the scene and device. Fast cuts can briefly reuse a stale depth map, and fine edges may show stretching. The model estimates depth from the source image and can misinterpret it.
- Physical Quest 3 controller alignment, stereo comfort, sustained playback speed and thermal behaviour need headset validation. Check a portrait photo, a moving foreground subject, a hard cut and ten minutes of playback before relying on the headset experience.
- The app uses native OpenGL ES and OpenXR. The iOS app’s Core ML package and Metal source are separate from this implementation.

## Credits

The [third-party notices](notices/README.md) cover the model, runtime libraries, typeface and NASA sample image.
