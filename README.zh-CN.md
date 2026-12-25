# KTOS Android USB 2.0 SDK

[English](README.md)

面向 **KC908** **KTOS** 自制固件 USB 2.0 High-Speed FunctionFS 通道的独立 Android Host（OTG）库（AAR）。包含纯 Kotlin USB 传输层、强类型协议客户端、HTTP 网络代理桥，以及内置的 NDK NEON 原生解码库 `libktos_usb2_jni.so`（`arm64-v8a`、`armeabi-v7a`）。

## 分支说明

| 分支 | 对应 KTOS 固件 | 说明 |
|---|---|---|
| `main` | **已发布** KTOS 固件 | 主线稳定分支，与当前已发布的 KTOS 固件版本保持兼容。 |
| `dev` | **未发布** KTOS 固件 | 开发分支，用于跟进尚未发布的 KTOS 固件新特性与协议扩展。 |

> **接口稳定性提示**：USB 2.0 通信协议与 SDK 接口仍在持续演进中，不同 KTOS 固件版本之间可能引入不向后兼容的变更。

## 模块与环境要求

| 项目 | 说明 |
|---|---|
| Gradle 模块 | `:ktos-usb2-sdk` |
| Namespace | `com.mfweb.ktos.usb2` |
| Maven 坐标 | `com.mfweb.ktos:ktos-usb2-sdk:1.1.0` |
| Android API 级别 | `minSdk 26`、`compileSdk 34` |
| 原生 ABI | `arm64-v8a`、`armeabi-v7a`（`libktos_usb2_jni.so`） |
| 运行时依赖 | 零第三方依赖（仅依赖 Android 系统框架与 Kotlin/Java 标准库；为支持可选的 USB2 共享网络桥在清单中声明了 `android.permission.INTERNET`） |

构建环境要求：
- JDK 17
- Android SDK `compileSdk 34`、Build-Tools `34.0.0`、NDK `25.1.8937393`
- 配置环境变量 `ANDROID_HOME` 或 `ANDROID_SDK_ROOT`（或在仓库根目录创建 `local.properties` 指定 `sdk.dir=/path/to/Android/Sdk`）

## 核心特性

1. **动态 USB 接口与端点发现**
   按自定义 USB 接口类 `0xFF / 0x90 / 0x08`（`KC908 USB2 MCP+IQ`）匹配设备，并根据 USB 描述符自动识别控制 Bulk IN/OUT 与流传输 Bulk IN 端点，兼容不同的复合 USB 设备配置。
2. **远程链路闸门与能力协商**
   `ping()` 返回 `KtosPingInfo`，包含远程链路开关状态（`enabled`）、设备能力标志（`screenMirrorSupported`、`virtualKeysSupported`、`netBridgeSupported`、`demodOutputSupported`、`subscriptionsSupported`、`pureDataSupported`）以及当前运行模式、订阅与带宽摘要。当设备端 USB2 远程链路未开启时，受控接口会抛出 `KtosGateClosedException`。
3. **双运行模式（`SCREEN_MIRROR` 与 `PURE_DATA`）**
   - **`SCREEN_MIRROR`（屏幕镜像模式）**：实时 800 × 480 屏幕镜像（`KSC1`，经 JNI 将 RLE16/RAW 脏矩形帧直接解码到 RGB565 `DirectByteBuffer`）、直接触控（`sendTouch*`）、全量虚拟按键 / 旋钮 / PTT（`sendKey*`、`sendKnob`、`sendPtt`、`KtosKeyCodes`），并支持并发后台遥测订阅（`BARO`、`ATTITUDE`、`GPS`、`POWER`、`EVENTS`）。
   - **`PURE_DATA`（纯数据模式）**：在 KC908 本机锁定全屏数据链路界面（支持本机 F5 退出回切），配合后台遥测提供高吞吐射频流（`IQ`、`DEMOD`、`SPECTRUM`、`RECEIVER`）。
   - 通过 `getUsb2Mode()`、`setUsb2Mode()`、`ensureUsb2Mode()` 与 `setModeChangedListener()` 管理模式切换；跨模式冲突操作会抛出 `KtosModeConflictException`。
4. **强类型数据订阅与实时带宽监控**
   - 支持经 EP3（`KTL1`）订阅推送流：`subscribe()`、`subscribeBaro()`、`subscribeAttitude()`、`subscribeGps()`、`subscribePower()`、`subscribeEvents()`、`subscribeSpectrum()`、`subscribeReceiver()`，也支持通过 `pollSubscription()` 按需拉取快照；解析后的帧和异步事件分别回调至 `setTelemetryListener()` 与 `setEventListener()`。
   - 通过 `bandwidthStatus()` 实时查询 USB 2.0 链路带宽占用（`KtosUsb2BwStatus`、`KtosUsb2BwLevel`：25 MB/s 线速预算下 `OK`、80% `WARN`、95% `CRITICAL`），并支持接收 `BW_WARNING` / `BW_CLEARED` 事件。
5. **高吞吐异步流传输（统一 EP3 解复用）**
   - 单条队列深度为 8 的 Android `UsbRequest` + `DirectByteBuffer` 异步管道统一解复用 `KIQ1`（原始 IQ）、`KDM1`（解调音频）、`KSC1`（屏幕镜像）与 `KTL1`（遥测）帧，并由 JNI NEON 完成原生解码。
   - 严格遵循 25 MB/s 线速预算（`CS16` ≤ 6 MSPS、无损 `BLOCK_BP` 宽带 ≤ 6 MSPS / 抽头 ≤ 5 MSPS、`PACK12` ≤ 8 MSPS），超限时抛出 `KtosRateLimitException`（除非设置 `clampRate = true`），并内置 500 ms 心跳保活匹配设备端 3 秒看门狗。
6. **完整 MCP 控制、媒体与 KCApp 管理**
   - 支持模式切换、参数读写、运行/停机/自动设置、800 点校准频谱读取（`readSpectrum()`）、接收机/信号源/解码器/录制/信道/遥测控制、二进制图片与实时 `@sstv` 画面下载（`downloadImage()`）、图片上传，以及 `.kcapp` 上传/列表/扫描/启停/控制台日志读取接口。
7. **USB2 流式共享网络代理桥**
   - `startNetworkBridge(KtosNetBridgeConfig)` / `stopNetworkBridge()` / `netStatus()` / `netBridgeStats()` 基于 `OP_NET_*` 协议将 Android 手机网络共享给 KC908，且无需开启远程模式闸门。
   - 支持有界内存流式 `http://` / `https://` 请求（`GET`、`POST`、`PUT`、`HEAD`、`DELETE`、`PATCH`）、`rx_window` 背压流控、独立看门狗心跳、可选 `allowedHosts` 白名单、`requestInterceptor` 钩子或自定义 `KtosNetHttpExecutor`。

## 快速上手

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
            // 读取 power.batteryMv、power.dcMv、power.usbMv、power.batteryPct 等电源遥测
        }
    })
    client.subscribePower(rateHz = 1)

    // 启动宽带 IQ 流前切换到纯数据模式
    client.ensureUsb2Mode(KtosUsb2Mode.PURE_DATA)
    client.startIqStream(
        config = KtosIqConfig(
            mode = KtosIqMode.WIDEBAND,
            codec = KtosIqCodec.BLOCK_BP,
            centerFreqHz = 100_000_000L,
            sampleRateHz = 2_000_000
        ),
        onFrame = { frame ->
            // 处理 frame.iq 中解码后的交织 int16 I/Q 样本
        }
    )

    val bw = client.bandwidthStatus()
    // 检查 bw.utilPct、bw.level、bw.totalWireBps 等带宽状态

    client.stopIqStream()
    client.clearSubscriptions()
}
```

## 编译、单测与本地发布

```sh
# macOS / Linux
./gradlew :ktos-usb2-sdk:testDebugUnitTest :ktos-usb2-sdk:assembleRelease :ktos-usb2-sdk:publishToMavenLocal

# Windows (PowerShell)
.\gradlew.bat :ktos-usb2-sdk:testDebugUnitTest :ktos-usb2-sdk:assembleRelease :ktos-usb2-sdk:publishToMavenLocal
```

输出产物：
- Release AAR：`ktos-usb2-sdk/build/outputs/aar/ktos-usb2-sdk-release.aar`
- Maven Local：`~/.m2/repository/com/mfweb/ktos/ktos-usb2-sdk/1.1.0/`

## 在应用项目中接入

### 方式 1：Maven 依赖

在应用的 `settings.gradle.kts` 中加入 `mavenLocal()`（或你的 Maven 仓库），在模块 `build.gradle.kts` 中添加依赖：

```kotlin
dependencies {
    implementation("com.mfweb.ktos:ktos-usb2-sdk:1.1.0")
}
```

### 方式 2：Gradle Composite Build

在应用的 `settings.gradle.kts` 中引入本仓库的本地路径：

```kotlin
includeBuild("/path/to/kc908-android-sdk") {
    dependencySubstitution {
        substitute(module("com.mfweb.ktos:ktos-usb2-sdk"))
            .using(project(":ktos-usb2-sdk"))
    }
}
```

## 许可证

本项目基于 [MIT License](LICENSE) 开源。
