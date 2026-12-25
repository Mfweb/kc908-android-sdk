# KTOS Android USB 2.0 SDK

[简体中文](README.zh-CN.md)

Standalone Android Host (OTG) library (AAR) for communicating with a **KC908** running **KTOS** custom firmware over USB 2.0 High-Speed FunctionFS. It provides a pure-Kotlin USB transport, typed protocol client, and HTTP network relay bridge together with the bundled NDK NEON native codec library `libktos_usb2_jni.so` (`arm64-v8a`, `armeabi-v7a`).

## Branch Strategy

| Branch | Target KTOS Firmware | Notes |
|---|---|---|
| `main` | **Released** KTOS firmware | Stable mainline branch aligned with the latest published KTOS firmware release. |
| `dev` | **Unreleased** KTOS firmware | Active development branch tracking upcoming firmware features and protocol additions. |

> **API Stability Notice:** The USB 2.0 wire protocol and SDK interfaces are still evolving and may introduce breaking changes between KTOS firmware releases.

## Module & Requirements

| Item | Details |
|---|---|
| Gradle module | `:ktos-usb2-sdk` |
| Namespace | `com.mfweb.ktos.usb2` |
| Maven coordinates | `com.mfweb.ktos:ktos-usb2-sdk:1.0.0` |
| Android API levels | `minSdk 26`, `compileSdk 34` |
| Native ABIs | `arm64-v8a`, `armeabi-v7a` (`libktos_usb2_jni.so`) |
| Runtime dependencies | None (Android framework + Kotlin/Java standard library only; declares `android.permission.INTERNET` for the optional USB2 network relay bridge) |

Build prerequisites:
- JDK 17
- Android SDK `compileSdk 34`, Build-Tools `34.0.0`, NDK `25.1.8937393`
- `ANDROID_HOME` or `ANDROID_SDK_ROOT` set in the environment (or `local.properties` with `sdk.dir=/path/to/Android/Sdk`)

## Key Features

1. **Dynamic USB Interface & Endpoint Discovery**
   Matches vendor-specific interface `0xFF / 0x90 / 0x08` (`KC908 USB2 MCP+IQ`) and resolves control Bulk IN/OUT and streaming Bulk IN endpoints dynamically from USB descriptors across composite USB configurations.
2. **Remote Gate & Capability Discovery**
   `ping()` returns `KtosPingInfo`, including the Remote Mode link gate state (`enabled`), device capability flags (`screenMirrorSupported`, `virtualKeysSupported`, `netBridgeSupported`, `demodOutputSupported`, `subscriptionsSupported`, `pureDataSupported`), and live mode, subscription, and bandwidth summaries. Gated RPCs throw `KtosGateClosedException` when the device's USB2 remote link is disabled.
3. **Operating Modes (`SCREEN_MIRROR` & `PURE_DATA`)**
   - **`SCREEN_MIRROR`**: Interactive 800 × 480 live screen mirroring (`KSC1`, RLE16/RAW dirty-rectangle decoding via JNI into an RGB565 `DirectByteBuffer`), direct touch (`sendTouch*`), full virtual keypad / rotary encoders / PTT (`sendKey*`, `sendKnob`, `sendPtt`, `KtosKeyCodes`), plus background telemetry subscriptions (`BARO`, `ATTITUDE`, `GPS`, `POWER`, `EVENTS`).
   - **`PURE_DATA`**: Locks the KC908 display into a dedicated fullscreen data-link view (with local F5 escape support) for high-throughput RF streaming (`IQ`, `DEMOD`, `SPECTRUM`, `RECEIVER`) alongside background telemetry.
   - Managed via `getUsb2Mode()`, `setUsb2Mode()`, `ensureUsb2Mode()`, and `setModeChangedListener()`; cross-mode operations throw `KtosModeConflictException`.
4. **Typed Subscriptions & Real-Time Bandwidth Monitoring**
   - Subscribe to push streams over EP3 (`KTL1`) using `subscribe()`, `subscribeBaro()`, `subscribeAttitude()`, `subscribeGps()`, `subscribePower()`, `subscribeEvents()`, `subscribeSpectrum()`, and `subscribeReceiver()`, or fetch on-demand snapshots via `pollSubscription()`. Receive parsed frames through `setTelemetryListener()` and asynchronous alerts through `setEventListener()`.
   - Inspect live USB 2.0 wire utilization via `bandwidthStatus()` (`KtosUsb2BwStatus`, `KtosUsb2BwLevel`: `OK`, `WARN` at 80%, `CRITICAL` at 95% of the 25 MB/s wire budget) and react to `BW_WARNING` / `BW_CLEARED` events.
5. **High-Throughput Async Streaming (Unified EP3 Demux)**
   - A queue-depth-8 Android `UsbRequest` + `DirectByteBuffer` async pipeline demultiplexes `KIQ1` (raw IQ), `KDM1` (demod audio), `KSC1` (screen mirror), and `KTL1` (telemetry) frames with JNI NEON decoding.
   - Enforces the 25 MB/s IQ wire budget (`CS16` ≤ 6 MSPS, lossless `BLOCK_BP` ≤ 6 MSPS wideband / ≤ 5 MSPS tap, `PACK12` ≤ 8 MSPS), throwing `KtosRateLimitException` unless `clampRate = true`, with a built-in 500 ms keepalive heartbeat matching the device's 3-second watchdog.
6. **MCP Control, Media & KCApp Management**
   - Mode switching, parameter read/write, run/stop/autoset, calibrated 800-point FFT spectrum readout (`readSpectrum()`), receiver/source/decoder/recording/channel/telemetry APIs, binary image & live `@sstv` download (`downloadImage()`), image upload, and `.kcapp` upload/list/scan/launch/stop/console APIs.
7. **Streaming USB2 Network Relay Bridge**
   - `startNetworkBridge(KtosNetBridgeConfig)` / `stopNetworkBridge()` / `netStatus()` / `netBridgeStats()` share Android internet connectivity with the KC908 over USB (`OP_NET_*`) without requiring the Remote Mode gate.
   - Supports bounded-memory streaming `http://` and `https://` requests (`GET`, `POST`, `PUT`, `HEAD`, `DELETE`, `PATCH`) with `rx_window` flow control, independent watchdog heartbeat, optional `allowedHosts` allowlist, `requestInterceptor`, or a custom `KtosNetHttpExecutor`.

## Quick Start

```kotlin
import android.hardware.usb.UsbManager
import com.mfweb.ktos.usb2.KtosIqCodec
import com.mfweb.ktos.usb2.KtosIqConfig
import com.mfweb.ktos.usb2.KtosIqMode
import com.mfweb.ktos.usb2.KtosUsb2Client
import com.mfweb.ktos.usb2.KtosUsb2Mode

val device = KtosUsb2Client.findDevices(usbManager).firstOrNull() ?: return
KtosUsb2Client.open(usbManager, device).use { client ->
    val info = client.ping()
    if (!info.enabled) return

    client.setTelemetryListener(onFrame = { frame ->
        frame.power?.let { power ->
            // Read power.batteryMv, power.dcMv, power.usbMv, power.batteryPct, etc.
        }
    })
    client.subscribePower(rateHz = 1)

    // Switch to Pure Data mode before starting wideband IQ streaming.
    client.ensureUsb2Mode(KtosUsb2Mode.PURE_DATA)
    client.startIqStream(
        config = KtosIqConfig(
            mode = KtosIqMode.WIDEBAND,
            codec = KtosIqCodec.BLOCK_BP,
            centerFreqHz = 100_000_000L,
            sampleRateHz = 2_000_000
        ),
        onFrame = { frame ->
            // Process decoded interleaved int16 I/Q samples in frame.iq
        }
    )

    val bw = client.bandwidthStatus()
    // Inspect bw.utilPct, bw.level, bw.totalWireBps ...

    client.stopIqStream()
    client.clearSubscriptions()
}
```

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

Add `mavenLocal()` (or your Maven repository) in `settings.gradle.kts`, then declare the dependency in your module's `build.gradle.kts`:

```kotlin
dependencies {
    implementation("com.mfweb.ktos:ktos-usb2-sdk:1.0.0")
}
```

### Option 2: Gradle Composite Build

Include your local checkout of this repository in `settings.gradle.kts`:

```kotlin
includeBuild("/path/to/kc908-android-sdk") {
    dependencySubstitution {
        substitute(module("com.mfweb.ktos:ktos-usb2-sdk"))
            .using(project(":ktos-usb2-sdk"))
    }
}
```

## License

Released under the [MIT License](LICENSE).
