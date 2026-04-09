# KuiklyWebsocket

Kotlin Multiplatform 的跨端 WebSocket 连接管理组件，为 Kuikly 框架提供可靠的 WebSocket 连接能力。

## 核心功能

### 1. 心跳机制 (Heartbeat / Ping-Pong)
- 定时发送 Ping，监听 Pong 响应
- 可配置心跳间隔、最大丢失次数
- 连续丢失 Pong 后自动判定连接已死，触发重连

### 2. 断线自动重连 (Auto-Reconnection) + 指数退避
- 连接断开后自动触发重连（非手动关闭场景）
- **指数退避策略**：2s → 4s → 8s → 16s → 32s → 60s（上限）
- 可选随机抖动（Jitter），避免多客户端同时重连造成雪崩

### 3. App 生命周期感知 (Lifecycle Awareness)
- **退到后台**：主动断开 WebSocket，停止心跳（节省电量）
- **回到前台**：立即重连

### 4. 网络状态主动防御 (Network Awareness)
- 监听 Wi-Fi ↔ 蜂窝切换，秒级主动重连（无需等待心跳超时）
- 网络断开时停止无效定时器省电
- 网络恢复时 0 延迟重连

### 5. 强制 WSS (TLS/SSL 加密)
- 配置校验默认强制要求 `wss://` 协议
- 满足 iOS ATS 和 Android Network Security Config 安全要求
- 提供 `allowCleartextInDebug` 开关，允许开发调试时使用 `ws://` 连接本地服务器

### 6. 二进制数据支持 (Binary Frame)
- 支持发送和接收 WebSocket Binary Frame
- `sendBinary(data: ByteArray)` 发送二进制数据
- `onBinaryMessage` 回调接收二进制数据
- 适用于 Protobuf、FlatBuffers 等高效二进制协议

### 7. 主线程回调保证 (Thread Safety)
- 所有事件回调（onConnected / onMessage / onBinaryMessage / onError 等）均保证在**主线程（UI 线程）**触发
- 业务方可在回调中直接更新 UI，无需手动切换线程

## 接入指南

### 跨端层
```kotlin
// KMP 模块
implementation("com.tencent.kuiklybase:KuiklyWebsocket:1.0.0-2.0.21")
```

### Android 原生层

1. 添加依赖（OkHttp 已包含在模块内部）：
```groovy
implementation("com.tencent.kuiklybase:KuiklyWebsocketAndroid:1.0.0-2.0.21")
```

2. 在 Adapter 中注册：
```kotlin
moduleExport(KRWebSocketModule.MODULE_NAME) { KRWebSocketModule() }
```

### iOS 原生层

通过 CocoaPods 引入：
```ruby
pod 'KuiklyWebsocketIOS', :git => 'https://github.com/Kuikly-contrib/KuiklyWebsocket', :branch => 'main'
```

> iOS 端继承 `KRBaseModule`，框架通过 `NSClassFromString` 自动发现，无需手动注册。

### 鸿蒙原生层

1. 在 `build.ohos.gradle.kts`  中添加 KMP 依赖：
```kotlin
val commonMain by getting {
    dependencies {
        implementation("com.tencent.kuiklybase:KuiklyWebsocket:1.0.0-2.0.21-KBA-010")
    }
}
```

2. 安装 HAR 包：
```bash
ohpm install @yuki8273/kuikly-websocket
```

3. 在 `KuiklyViewDelegate` 中注册：
```ets
import { KRWebSocketModule } from '@yuki8273/kuikly-websocket'

// getCustomRenderModuleCreatorRegisterMap() 中添加：
map.set(KRWebSocketModule.MODULE_NAME, () => new KRWebSocketModule())
```

### 快速使用

```kotlin
// 1. 创建管理器并配置
val wsManager = WebSocketManager()
wsManager.configure("wss://your-server.com/ws") {
    heartbeat {
        intervalMs = 15_000L
        maxMissedPongs = 3
    }
    reconnect {
        enabled = true
        initialDelayMs = 2_000L
        maxDelayMs = 60_000L
    }
    lifecycleAware = true

    // 文本消息回调（主线程，可直接更新 UI）
    onMessage = { data -> println("收到文本: $data") }
    // 二进制消息回调（主线程，适用于 Protobuf 等）
    onBinaryMessage = { bytes -> println("收到二进制: ${bytes.size} 字节") }
    onConnected = { url -> println("已连接: $url") }
    onDisconnected = { reason, _, _ -> println("已断开: $reason") }
}

// 2. 连接
wsManager.connect()

// 3. 发送文本消息（原始字符串，格式由业务方决定）
wsManager.send("Hello WebSocket!")
wsManager.send("""{"type":"chat","content":"Hi"}""")

// 4. 发送二进制消息（ByteArray）
wsManager.sendBinary(byteArrayOf(0x01, 0x02, 0x03))

// 5. App 生命周期
wsManager.onAppBackground()  // 退到后台
wsManager.onAppForeground()  // 回到前台

// 6. 断开连接
wsManager.disconnect()
```

#### Debug 模式（允许 ws:// 明文连接）

```kotlin
// 本地调试时可以连接未加密的 WebSocket 服务器
wsManager.configure("ws://192.168.1.100:8080/ws") {
    allowCleartextInDebug = true  // 仅 Debug 包使用，Release 包请确保为 false
    onMessage = { data -> println("收到: $data") }
}
```

### 在 Kuikly Pager 中使用

```kotlin
class MyPage : BasePager() {
    override fun createExternalModules(): Map<String, Module>? {
        return mapOf(
            WebSocketModule.MODULE_NAME to WebSocketModule()
        )
    }

    override fun created() {
        super.created()
        val wsModule = acquireModule<WebSocketModule>(WebSocketModule.MODULE_NAME)
        wsModule.ensureBridge()  // 必须在首次使用前调用
        wsModule.manager.configure("wss://example.com/ws") {
            // ... 配置
        }
        wsModule.manager.connect()
    }
}
```

## 核心 API

### WebSocketManager

| 方法 | 说明 |
|------|------|
| `configure(url, block)` | 配置 WebSocket 参数 |
| `connect()` | 建立连接 |
| `disconnect(code, reason)` | 断开连接（不触发重连） |
| `send(data)` | 发送文本数据（String） |
| `sendBinary(data)` | 发送二进制数据（ByteArray） |
| `onAppBackground()` | 通知 App 进入后台 |
| `onAppForeground()` | 通知 App 回到前台 |
| `addEventListener(listener)` | 添加事件监听器 |
| `removeEventListener(listener)` | 移除事件监听器 |
| `destroy()` | 销毁管理器，释放资源 |

### WebSocketConfig

支持 DSL 分组和平铺两种配置写法：

```kotlin
wsManager.configure("wss://example.com/ws") {
    // === 分组写法 ===
    heartbeat {
        enabled = true
        intervalMs = 15_000L
        maxMissedPongs = 3
        pingPayload = ""         // 自定义 Ping 内容
    }
    reconnect {
        enabled = true
        maxAttempts = Int.MAX_VALUE
        initialDelayMs = 2_000L
        maxDelayMs = 60_000L
        backoffMultiplier = 2.0
        jitterEnabled = true
        jitterFactor = 0.25
    }

    // === 平铺写法（兼容代理） ===
    enableHeartbeat = true
    heartbeatIntervalMs = 15_000L
    enableReconnect = true

    // === 基础属性 ===
    connectTimeoutMs = 10_000L
    lifecycleAware = true
    allowCleartextInDebug = false  // Debug 模式允许 ws://
    headers = mapOf("Authorization" to "Bearer token")

    // === 事件回调（全部在主线程触发，可直接更新 UI）===
    onConnected = { url -> }
    onDisconnected = { reason, code, msg -> }
    onMessage = { data -> }        // 文本消息，原始字符串
    onBinaryMessage = { bytes -> }  // 二进制消息，ByteArray
    onError = { error -> }
    onStateChanged = { oldState, newState -> }
    onReconnecting = { attempt, delayMs -> }
    onHeartbeat = { type -> }
}
```

### WebSocketEvent（事件类型）

| 事件 | 说明 |
|------|------|
| `Connected(url)` | 连接成功 |
| `Disconnected(reason, code, message)` | 连接断开 |
| `MessageReceived(data)` | 收到文本消息（String） |
| `BinaryMessageReceived(data)` | 收到二进制消息（ByteArray） |
| `Error(error)` | 发生错误 |
| `StateChanged(oldState, newState)` | 状态变化 |
| `Heartbeat(type)` | 心跳事件 |
| `Reconnecting(attempt, delayMs)` | 重连事件 |
| `NetworkChanged(isAvailable, networkType)` | 网络状态变化 |

### 状态调试组件（可选）

```kotlin
// 在 UI 中展示 WebSocket 状态
WebSocketStatusView(manager = wsManager) {
    showUrl = true
    showHeartbeat = true
    theme {
        backgroundColor = 0xFFF5F5F5
        textColor = 0xFF333333
    }
}
```
