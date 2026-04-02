# KuiklyWebsocket

基于 Kotlin Multiplatform 的跨端 WebSocket 通信组件，为 Kuikly 框架提供完整的 WebSocket 能力封装。

## 核心功能

### 1. 心跳机制 (Heartbeat / Ping-Pong)
- 定时发送 Ping，监听 Pong 响应
- 可配置心跳间隔（默认 15 秒）、超时时间、最大丢失次数
- 连续丢失 Pong 后自动判定连接已死，触发重连

### 2. 断线自动重连 (Auto-Reconnection) + 指数退避
- 连接断开后自动触发重连（非手动关闭场景）
- **指数退避策略**：2s → 4s → 8s → 16s → 32s → 60s（上限）
- 可选随机抖动（Jitter），避免多客户端同时重连造成雪崩

### 3. App 生命周期感知 (Lifecycle Awareness)
- **退到后台**：主动断开 WebSocket，停止心跳（节省电量）
- **回到前台**：立即重连，并触发离线消息拉取回调

### 4. 消息可靠性保证 (QoS / ACK 机制)
- 每条消息携带唯一 `msgId`，存入待发送队列
- 收到服务端 ACK 后才从队列删除
- 超时自动重发（可配置最大重试次数）
- 断线重连后自动重发队列中的消息

### 5. 强制 WSS (TLS/SSL 加密)
- 配置校验强制要求 `wss://` 协议
- 满足 iOS ATS 和 Android Network Security Config 安全要求

## 接入指南

### Maven 依赖

```kotlin
// KMP 模块
implementation("com.tencent.kuiklybase:KuiklyWebsocket:{version}")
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
    qos {
        enableAck = true
        maxRetries = 3
    }
    lifecycleAware = true

    onMessage = { msg -> println("收到: ${msg.content}") }
    onConnected = { url -> println("已连接: $url") }
    onDisconnected = { reason, _, _ -> println("已断开: $reason") }
}

// 2. 连接
wsManager.connect()

// 3. 发送消息
val msgId = wsManager.send("Hello WebSocket!")

// 4. App 生命周期
wsManager.onAppBackground()  // 退到后台
wsManager.onAppForeground()  // 回到前台

// 5. 断开连接
wsManager.disconnect()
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
| `send(content, extra)` | 发送文本消息，返回 msgId |
| `sendMessage(message)` | 发送完整消息对象 |
| `onAppBackground()` | 通知 App 进入后台 |
| `onAppForeground()` | 通知 App 回到前台 |
| `addEventListener(listener)` | 添加事件监听器 |
| `removeEventListener(listener)` | 移除事件监听器 |
| `getPendingQueueSize()` | 获取待发送队列大小 |
| `getUnackedCount()` | 获取未确认消息数量 |
| `clearPendingQueue()` | 清空待发送队列 |
| `destroy()` | 销毁管理器，释放资源 |

### WebSocketConfig

支持 DSL 分组和平铺两种配置写法：

```kotlin
wsManager.configure("wss://example.com/ws") {
    // === 分组写法 ===
    heartbeat {
        enabled = true
        intervalMs = 15_000L
        timeoutMs = 5_000L
        maxMissedPongs = 3
        pingPayload = ""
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
    qos {
        enableAck = true
        messageTimeoutMs = 10_000L
        maxRetries = 3
        maxQueueSize = 100
        resendOnReconnect = true
    }

    // === 平铺写法（兼容代理） ===
    enableHeartbeat = true
    heartbeatIntervalMs = 15_000L
    enableReconnect = true
    enableAck = true

    // === 基础属性 ===
    connectTimeoutMs = 10_000L
    lifecycleAware = true
    fetchOfflineOnResume = true
    headers = mapOf("Authorization" to "Bearer token")

    // === 事件回调 ===
    onConnected = { url -> }
    onDisconnected = { reason, code, msg -> }
    onMessage = { message -> }
    onError = { error -> }
    onStateChanged = { oldState, newState -> }
    onReconnecting = { attempt, delayMs -> }
    onMessageAcked = { msgId -> }
    onHeartbeat = { type -> }
    onFetchOfflineMessages = { }
}
```

### WebSocketEvent（事件类型）

| 事件 | 说明 |
|------|------|
| `Connected(url)` | 连接成功 |
| `Disconnected(reason, code, message)` | 连接断开 |
| `MessageReceived(message)` | 收到消息 |
| `MessageAcked(msgId)` | 消息已确认 |
| `Error(error)` | 发生错误 |
| `StateChanged(oldState, newState)` | 状态变化 |
| `Heartbeat(type)` | 心跳事件 |
| `Reconnecting(attempt, delayMs)` | 重连事件 |

### 状态调试组件（可选）

```kotlin
// 在 UI 中展示 WebSocket 状态
WebSocketStatusView(manager = wsManager) {
    showUrl = true
    showHeartbeat = true
    showQueue = true
    theme {
        backgroundColor = 0xFFF5F5F5
        textColor = 0xFF333333
    }
}
```

## 原生端集成

### Android

1. 添加 OkHttp 依赖：
```groovy
implementation("com.squareup.okhttp3:okhttp:4.12.0")
```

2. 复制 `KuiklyWebsocketAndroid/` 目录中的 `KRWebSocketModule.kt` 到项目中

3. 在 Adapter 中注册：
```kotlin
override fun createExternalModule(moduleName: String): KuiklyRenderExternalModule? {
    if (moduleName == "KRWebSocketModule") return KRWebSocketModule()
    return null
}
```

### iOS

1. 复制 `KuiklyWebsocketIOS/` 目录中的 `KRWebSocketModule.h` 和 `KRWebSocketModule.m` 到项目中

2. 在 Adapter 中注册：
```objc
- (id<KuiklyRenderExternalModule>)createExternalModuleWithName:(NSString *)moduleName {
    if ([moduleName isEqualToString:@"KRWebSocketModule"]) {
        return [[KRWebSocketModule alloc] init];
    }
    return nil;
}
```

### 鸿蒙

1. 复制 `KuiklyWebsocketOhos/` 目录中的 `KRWebSocketModule.ets` 到项目中

2. 在 Adapter 中注册：
```ets
createExternalModule(moduleName: string): KuiklyRenderExternalModule | null {
    if (moduleName === 'KRWebSocketModule') return new KRWebSocketModule()
    return null
}
```

## 发布到 Maven

```bash
# 默认发布（配置从 gradle.properties 读取）
./publish-maven.sh

# 指定版本
./publish-maven.sh -v 1.0.1

# 发布 SNAPSHOT
./publish-maven.sh -s true

# 发布到本地（调试用）
./publish-maven.sh -l true
```

## 源码结构

```
KuiklyWebsocket/
├── KuiklyWebsocket/              # KMP 核心组件模块
│   └── src/commonMain/kotlin/com/tencent/kuiklybase/websocket/
│       ├── WebSocketData.kt             # 数据模型（状态、消息、事件）
│       ├── WebSocketConfig.kt           # 配置类（心跳/重连/ACK/DSL 分组）
│       ├── WebSocketManager.kt          # 核心管理器（5 大功能实现）
│       ├── WebSocketNativeBridge.kt     # 原生端桥接接口定义
│       ├── WebSocketModule.kt           # Kuikly Module 封装
│       └── WebSocketView.kt            # 状态监控 UI 组件（可选）
├── KuiklyWebsocketAndroid/              # Android 原生 Module
│   └── KRWebSocketModule.kt            # 基于 OkHttp WebSocket
├── KuiklyWebsocketIOS/                  # iOS 原生 Module
│   ├── KRWebSocketModule.h
│   └── KRWebSocketModule.m             # 基于 NSURLSessionWebSocketTask
├── KuiklyWebsocketOhos/                 # 鸿蒙原生 Module
│   └── KRWebSocketModule.ets           # 基于 @ohos.net.webSocket
├── shared/                              # Demo 共享模块
│   └── WebSocketDemoPage.kt            # Demo 页面
├── androidApp/                          # Android Demo 宿主
├── iosApp/                              # iOS Demo 宿主
├── ohosApp/                             # 鸿蒙 Demo 宿主
├── publish-maven.sh                     # 发布脚本
└── README.md
```

## 注意事项

1. **必须使用 `wss://`**：组件强制要求加密连接，配置校验会拦截 `ws://` 地址
2. **心跳间隔建议 15~30 秒**：太短浪费流量，太长可能被 NAT 超时
3. **指数退避不要修改为固定间隔**：固定间隔重连在大规模断线时会导致服务端雪崩
4. **ACK 机制需要服务端配合**：服务端收到消息后需返回 ACK 格式的响应
5. **后台断开是设计如此**：移动端后台长连接浪费电量，应依赖系统推送通知
6. **销毁时必须调用 `destroy()`**：避免定时器泄漏和内存泄漏
