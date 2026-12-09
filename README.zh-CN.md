# KTOS Android USB 2.0 SDK (`com.mfweb.ktos:ktos-usb2-sdk`)

[English](README.md)

> **测试阶段提示**：目前 USB2 Android SDK 仍处于测试阶段，底层 USB 2.0 通信协议与 SDK 接口尚未冻结，后续可能发生大幅度破坏性变更（不保证向后兼容）。

面向 **KC908 / KTOS** 自制固件 USB 2.0 High-Speed FunctionFS 通道的独立 Android Host（OTG）SDK（AAR），内含 NDK NEON 原生解码库 `libktos_usb2_jni.so`，可直接独立编译、发布与开源分发，无任何外部固件仓库路径依赖。

## 模块结构

| 模块 | Namespace / Maven 坐标 | 说明 |
|---|---|---|
| `:ktos-usb2-sdk` | `com.mfweb.ktos.usb2` / `com.mfweb.ktos:ktos-usb2-sdk:1.0.0` | Android Library（AAR），含纯 Kotlin 协议/传输/网络桥接实现与 `libktos_usb2_jni.so`（`arm64-v8a`、`armeabi-v7a`） |

## 核心特性

1. **零硬编码动态端点发现**：按 USB 接口类 `0xFF / 0x90 / 0x08` 匹配，并按描述符顺序识别 3 个 Bulk 端点（第 1 个 Bulk IN 为控制回复、第 1 个 Bulk OUT 为控制请求、第 2 个 Bulk IN 为专用 IQ/屏幕镜像流），兼容 Debug 三合一与 Release 二合一复合设备，且不限制 KC908 机型/射频板状态。
2. **远程模式 FN3 闸门感知**：`ping()` 在通路未开启时返回 `enabled = false`（同时上报 `screenMirrorSupported` / `virtualKeysSupported` / `netBridgeSupported` 能力），其他接口明确抛出 `KtosGateClosedException`。
3. **实时屏幕镜像、直接触控与全量虚拟按键**：
   - `startScreenMirror()` / `requestScreenKeyframe()` / `stopScreenMirror()` / `screenStatus()`：经 EP3 IN 异步 `UsbRequest` QD=8 接收多分片 `KSC1` 脏矩形帧，原生 JNI 直接解 RLE16 到 800×480 RGB565 `DirectByteBuffer`（零 GC、丢片自动请求关键帧、自动 1 秒保活，与原始 IQ 流自动互斥切换）；
   - `sendTouch()` / `sendTouchDown/Move/Up/Click()`（`OP_TOUCH_INPUT 0x34`）：支持直接点击列表/状态栏与平滑拖动接收机/频谱仪/比较仪光标；
   - `sendKey()` / `sendKeyTap/Long/Repeat/Raw()` / `sendKnob()` / `sendPtt()`（`OP_KEY_INPUT 0x35`）+ `KtosKeyCodes`：覆盖全部 37 颗 KC908 物理键、SHIFT 组合、长按、加速连发、`0x7F1C` 强退、3 路旋钮与 PTT（断连自动释放）。
4. **全量 MCP + 图像 + KCApp 导出**：
   - 模式切换、参数读写、运行/停机/自动设置、800 点校准频谱 FFT（内置零分配快速解析器）；
   - 接收机、信号源、PTT、录制、VSA、软件 GPS/轨迹、DRM30/DRM+、APRS/SSTV 解码器、信道管理、JSON 遥测、面板按键/旋钮/触摸仿真；
   - `OP_IMAGE` 二进制图片与 `@sstv` 实时画面下载、PNG/JPEG/BMP 上传、`.kcapp` 上传/扫描/启停/`app_console` 日志拉取。
5. **安全限速与高吞吐异步 IQ 流**：
   - EP3 IN 采用 Android `UsbRequest` QD=8 + `DirectByteBuffer` 零拷贝异步读取 + JNI NEON 解码；
   - 硬限制 25 MB/s 带宽预算（`CS16` ≤ 6 MSPS、`BLOCK_BP` 无损 ≤ 6 MSPS / `TAP` ≤ 5 MSPS、`PACK12` ≤ 8 MSPS），留足 >40% USB 2.0 余量保证并发 MCP 流畅；
   - 内置 1 秒自动心跳保活（匹配设备端 3 秒断链自动停流保护）。
6. **USB2 共享网络流式代理桥**：
   - `startNetworkBridge(KtosNetBridgeConfig)` / `stopNetworkBridge()` / `netStatus()` / `netBridgeStats()`：基于 `OP_NET_* (0x40..0x45)` 协议，无需开启远程模式 FN3，即可将 Android 手机网络共享给 KC908（供机内「系统更新 → USB2 更新」与「关于 → 导出日志 → USB2 上传」以及任意后续机内功能使用）；
   - 默认 `allowAnyHost = true`，支持任意 `http://` / `https://` 地址与 `GET/POST/PUT/HEAD/DELETE` 方法，直接走 Android 正常 DNS 解析与系统 TLS 校验证书，可选配置 `allowedHosts` 白名单、`requestInterceptor` 拦截/改写钩子或自定义 `KtosNetHttpExecutor`（如 OkHttp）；
   - 全链路有界内存流式传输：大文件下载按 KC908 通告的 `rx_window` 逐块背压流式回传，大文件上传经 `OP_NET_REQ_BODY` 逐块拉取，独立心跳维持设备端 4 秒看门狗在线并即时响应取消。

## 环境要求

- JDK 17
- Android SDK `compileSdk 34` / Build-Tools `34.0.0` / NDK `25.1.8937393`
- 配置 `ANDROID_HOME` / `ANDROID_SDK_ROOT`，或在根目录创建 `local.properties` 指定 `sdk.dir`
- 零第三方运行时依赖（仅依赖 Android 系统框架与 Kotlin/Java 标准库；为支持可选 USB2 共享网络桥在清单中声明了 `android.permission.INTERNET`）

## 编译、单测与本地发布

```sh
# macOS / Linux
./gradlew :ktos-usb2-sdk:testDebugUnitTest :ktos-usb2-sdk:assembleRelease :ktos-usb2-sdk:publishToMavenLocal

# Windows (PowerShell)
.\gradlew.bat :ktos-usb2-sdk:testDebugUnitTest :ktos-usb2-sdk:assembleRelease :ktos-usb2-sdk:publishToMavenLocal
```

输出产物：
- Release AAR：`ktos-usb2-sdk/build/outputs/aar/ktos-usb2-sdk-release.aar`
- Maven Local 坐标：`~/.m2/repository/com/mfweb/ktos/ktos-usb2-sdk/1.0.0/`

## 在应用项目中接入

### 方式 1：Maven 依赖（发布至 Maven Local / 远程仓库）

在应用的 `settings.gradle.kts` 加入 `mavenLocal()`（或对应仓库），在模块 `build.gradle.kts` 中声明：

```kotlin
dependencies {
    implementation("com.mfweb.ktos:ktos-usb2-sdk:1.0.0")
}
```

### 方式 2：Gradle Composite Build 本地源码联动

在应用的 `settings.gradle.kts` 中加入：

```kotlin
includeBuild("../sdk") {
    dependencySubstitution {
        substitute(module("com.mfweb.ktos:ktos-usb2-sdk"))
            .using(project(":ktos-usb2-sdk"))
    }
}
```

## 许可证

本 SDK 以 [MIT License](LICENSE) 开源。
