# KTOS Android USB 2.0 SDK (`com.mfweb.ktos:ktos-usb2-sdk`)

[简体中文](README.zh-CN.md)

> **Warning / Preview Notice**: The USB2 Android SDK is currently under active testing. Both the underlying USB 2.0 wire protocol and SDK APIs are not yet frozen and may undergo major breaking changes without backward compatibility.

Standalone Android Host (OTG) SDK (AAR) for the **KC908 / KTOS** custom firmware USB 2.0 High-Speed FunctionFS link. Bundles the NDK NEON native codec library `libktos_usb2_jni.so` and builds, publishes, and distributes independently with zero external repository path dependencies.

## Module Overview

| Module | Namespace / Maven Coordinates | Description |
|---|---|---|
| `:ktos-usb2-sdk` | `com.mfweb.ktos.usb2` / `com.mfweb.ktos:ktos-usb2-sdk:1.0.0` | Android Library (AAR) providing pure-Kotlin USB protocol, transport, client, and HTTP network relay bridge plus `libktos_usb2_jni.so` (`arm64-v8a`, `armeabi-v7a`) |

## Key Features

1. **Zero-Hardcode Dynamic Endpoint Discovery**: Matches USB vendor interface `0xFF / 0x90 / 0x08` and identifies all three bulk endpoints in descriptor order (first Bulk IN for control replies, first Bulk OUT for control requests, second Bulk IN for dedicated IQ / screen mirror streaming). Works across Debug and Release composite USB gadgets without hardware variant restrictions.
2. **Remote Mode FN3 Gate Awareness**: `ping()` returns `enabled = false` when the remote link gate is closed (while reporting `screenMirrorSupported`, `virtualKeysSupported`, and `netBridgeSupported` capabilities). Other gated RPCs throw `KtosGateClosedException`.
3. **Live Screen Mirroring, Direct Touch, and Full Virtual Keypad**:
   - `startScreenMirror()` / `requestScreenKeyframe()` / `stopScreenMirror()` / `screenStatus()`: receives multi-chunk `KSC1` dirty-rectangle frames over async EP3 IN `UsbRequest` (QD=8) and decodes RLE16 natively via JNI into an 800x480 RGB565 `DirectByteBuffer` (zero-GC, automatic keyframe recovery on drops, 1 s keepalive, automatic mutual exclusion with raw IQ streaming).
   - `sendTouch()` / `sendTouchDown/Move/Up/Click()` (`OP_TOUCH_INPUT 0x34`): supports direct UI taps and smooth marker/cursor dragging across Receiver, Spectrum, and Correlator views.
   - `sendKey()` / `sendKeyTap/Long/Repeat/Raw()` / `sendKnob()` / `sendPtt()` (`OP_KEY_INPUT 0x35`) + `KtosKeyCodes`: covers all 37 physical KC908 keys, SHIFT combinations, long press, repeat acceleration, `0x7F1C` force exit, 3 rotary encoders, and PTT (auto-released on disconnect).
4. **Complete MCP, Image, and KCApp APIs**:
   - Mode switching, parameter read/write, run/stop/autoset, calibrated 800-point FFT spectrum trace read (with zero-allocation fast JSON parser).
   - Receiver, Signal Source, PTT, recording, VSA, software GPS/tracks, DRM30/DRM+, APRS/SSTV decoders, channel management, JSON telemetry, and panel input simulation.
   - `OP_IMAGE` binary image & live `@sstv` download, PNG/JPEG/BMP upload, `.kcapp` install/scan/launch/stop, and `app_console` log retrieval.
5. **Rate-Safe High-Throughput Async IQ Streaming**:
   - EP3 IN uses Android `UsbRequest` (QD=8) + `DirectByteBuffer` zero-copy async reads and JNI NEON decoding.
   - Enforces a 25 MB/s wire budget (`CS16` <= 6 MSPS, lossless `BLOCK_BP` <= 6 MSPS / `TAP` <= 5 MSPS, `PACK12` <= 8 MSPS), leaving >40% USB 2.0 headroom for concurrent MCP traffic.
   - Built-in 1-second keepalive heartbeat matching the device's 3-second link-loss auto-stop safeguard.
6. **Streaming USB2 Network Relay Bridge**:
   - `startNetworkBridge(KtosNetBridgeConfig)` / `stopNetworkBridge()` / `netStatus()` / `netBridgeStats()`: implements `OP_NET_* (0x40..0x45)` to share Android internet connectivity with KC908 without requiring Remote Mode FN3 (for on-device USB2 firmware updates, log uploads, and future network features).
   - Defaults to `allowAnyHost = true` for `http://` and `https://` (`GET/POST/PUT/HEAD/DELETE`) using standard Android DNS and system TLS certificate verification, with optional `allowedHosts` allowlist, `requestInterceptor`, or custom `KtosNetHttpExecutor`.
   - Bounded-memory end-to-end streaming with `rx_window` backpressure on downloads, chunked `OP_NET_REQ_BODY` uploads, independent keepalive for the 4 s device watchdog, and immediate cancellation propagation.

## Requirements

- JDK 17
- Android SDK `compileSdk 34` / Build-Tools `34.0.0` / NDK `25.1.8937393`
- Set `ANDROID_HOME` / `ANDROID_SDK_ROOT`, or create `local.properties` with `sdk.dir=/path/to/Android/Sdk`
- Zero third-party runtime dependencies (uses only Android framework APIs and Kotlin/Java standard libraries; declares `android.permission.INTERNET` for the optional USB2 network relay bridge)

## Build, Test, and Publish Locally

```sh
# macOS / Linux
./gradlew :ktos-usb2-sdk:testDebugUnitTest :ktos-usb2-sdk:assembleRelease :ktos-usb2-sdk:publishToMavenLocal

# Windows (PowerShell)
.\gradlew.bat :ktos-usb2-sdk:testDebugUnitTest :ktos-usb2-sdk:assembleRelease :ktos-usb2-sdk:publishToMavenLocal
```

Outputs:
- Release AAR: `ktos-usb2-sdk/build/outputs/aar/ktos-usb2-sdk-release.aar`
- Maven Local: `~/.m2/repository/com/mfweb/ktos/ktos-usb2-sdk/1.0.0/`

## Integrating Into an App

### Option 1: Maven Dependency

Add `mavenLocal()` (or your Maven repository) in `settings.gradle.kts`, then add the dependency in your module's `build.gradle.kts`:

```kotlin
dependencies {
    implementation("com.mfweb.ktos:ktos-usb2-sdk:1.0.0")
}
```

### Option 2: Gradle Composite Build

Include the local SDK project in `settings.gradle.kts`:

```kotlin
includeBuild("../sdk") {
    dependencySubstitution {
        substitute(module("com.mfweb.ktos:ktos-usb2-sdk"))
            .using(project(":ktos-usb2-sdk"))
    }
}
```

## License

Released under the [MIT License](LICENSE).
