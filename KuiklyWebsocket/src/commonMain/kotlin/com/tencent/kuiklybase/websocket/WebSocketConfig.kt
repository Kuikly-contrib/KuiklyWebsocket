package com.tencent.kuiklybase.websocket

/**
 * KuiklyWebsocket 配置类
 *
 * 支持 DSL 分组 + 平铺兼容两种写法：
 * ```kotlin
 * WebSocketClient("wss://example.com/ws") {
 *     // 平铺写法
 *     enableHeartbeat = true
 *     heartbeatIntervalMs = 15000L
 *
 *     // 分组写法
 *     heartbeat {
 *         intervalMs = 15000L
 *         timeoutMs = 5000L
 *         maxMissedPongs = 3
 *     }
 *     reconnect {
 *         enabled = true
 *         maxAttempts = Int.MAX_VALUE
 *         initialDelayMs = 2000L
 *     }
 *     qos {
 *         enableAck = true
 *         messageTimeoutMs = 10000L
 *     }
 * }
 * ```
 */
class WebSocketConfig {

    // ===== 基础属性 =====

    /** WebSocket 连接地址（必须使用 wss:// 协议） */
    var url: String = ""

    /** 自定义请求头 */
    var headers: Map<String, String> = emptyMap()

    /** 连接超时时间（毫秒） */
    var connectTimeoutMs: Long = 10_000L

    /** 是否在创建后立即连接 */
    var autoConnect: Boolean = true

    /** 是否启用 App 生命周期感知 */
    var lifecycleAware: Boolean = true

    /** 回到前台时是否自动拉取离线消息 */
    var fetchOfflineOnResume: Boolean = true

    // ===== 事件回调 =====

    /** 连接成功回调 */
    var onConnected: ((String) -> Unit)? = null

    /** 连接断开回调 */
    var onDisconnected: ((WebSocketCloseReason, Int, String) -> Unit)? = null

    /** 收到消息回调 */
    var onMessage: ((WebSocketMessage) -> Unit)? = null

    /** 错误回调 */
    var onError: ((String) -> Unit)? = null

    /** 状态变化回调 */
    var onStateChanged: ((WebSocketState, WebSocketState) -> Unit)? = null

    /** 重连事件回调 */
    var onReconnecting: ((Int, Long) -> Unit)? = null

    /** 消息 ACK 回调 */
    var onMessageAcked: ((String) -> Unit)? = null

    /** 心跳事件回调 */
    var onHeartbeat: ((HeartbeatType) -> Unit)? = null

    /** 回到前台时的离线消息拉取回调（业务方实现具体拉取逻辑） */
    var onFetchOfflineMessages: (() -> Unit)? = null

    // ===== DSL 分组属性 =====

    internal val heartbeatOptions = HeartbeatOptions()
    internal val reconnectOptions = ReconnectOptions()
    internal val qosOptions = QoSOptions()

    /** 心跳配置分组 */
    fun heartbeat(block: HeartbeatOptions.() -> Unit) {
        heartbeatOptions.block()
    }

    /** 重连配置分组 */
    fun reconnect(block: ReconnectOptions.() -> Unit) {
        reconnectOptions.block()
    }

    /** 消息可靠性配置分组 */
    fun qos(block: QoSOptions.() -> Unit) {
        qosOptions.block()
    }

    // ===== 向后兼容代理属性 =====

    /** 是否启用心跳 */
    var enableHeartbeat: Boolean
        get() = heartbeatOptions.enabled
        set(value) { heartbeatOptions.enabled = value }

    /** 心跳间隔（毫秒） */
    var heartbeatIntervalMs: Long
        get() = heartbeatOptions.intervalMs
        set(value) { heartbeatOptions.intervalMs = value }

    /** 是否启用自动重连 */
    var enableReconnect: Boolean
        get() = reconnectOptions.enabled
        set(value) { reconnectOptions.enabled = value }

    /** 是否启用消息 ACK */
    var enableAck: Boolean
        get() = qosOptions.enableAck
        set(value) { qosOptions.enableAck = value }

    /**
     * 校验配置合法性
     */
    internal fun validate(): List<String> {
        val errors = mutableListOf<String>()
        if (url.isBlank()) {
            errors.add("WebSocket URL 不能为空")
        }
        if (!url.startsWith("wss://")) {
            errors.add("必须使用 wss:// 协议以确保安全（iOS ATS 和 Android Network Security Config 要求）")
        }
        if (heartbeatOptions.enabled && heartbeatOptions.intervalMs < 1000L) {
            errors.add("心跳间隔不能小于 1 秒")
        }
        if (reconnectOptions.enabled && reconnectOptions.initialDelayMs < 500L) {
            errors.add("重连初始延迟不能小于 500 毫秒")
        }
        return errors
    }
}

/**
 * 心跳配置
 */
class HeartbeatOptions {
    /** 是否启用心跳 */
    var enabled: Boolean = true

    /** 心跳发送间隔（毫秒），默认 15 秒 */
    var intervalMs: Long = 15_000L

    /** 等待 Pong 响应超时时间（毫秒），默认 5 秒 */
    var timeoutMs: Long = 5_000L

    /** 连续丢失 Pong 的最大次数，超过后认为连接已死 */
    var maxMissedPongs: Int = 3

    /** 自定义 Ping 消息内容（默认空字符串） */
    var pingPayload: String = ""
}

/**
 * 断线重连配置（指数退避）
 */
class ReconnectOptions {
    /** 是否启用自动重连 */
    var enabled: Boolean = true

    /** 最大重连次数，默认无限重连 */
    var maxAttempts: Int = Int.MAX_VALUE

    /** 初始重连延迟（毫秒），默认 2 秒 */
    var initialDelayMs: Long = 2_000L

    /** 最大重连延迟（毫秒），默认 60 秒 */
    var maxDelayMs: Long = 60_000L

    /** 退避倍数，默认 2.0（每次延迟翻倍） */
    var backoffMultiplier: Double = 2.0

    /** 是否添加随机抖动（避免多客户端同时重连导致雪崩） */
    var jitterEnabled: Boolean = true

    /** 抖动系数（0.0 ~ 1.0），默认 0.25 */
    var jitterFactor: Double = 0.25

    /**
     * 计算第 N 次重连的延迟时间（指数退避 + 可选抖动）
     */
    fun calculateDelay(attempt: Int): Long {
        // 指数退避：initialDelay * multiplier^(attempt-1)
        var delay = initialDelayMs
        repeat(attempt - 1) {
            delay = (delay * backoffMultiplier).toLong()
            if (delay > maxDelayMs) {
                delay = maxDelayMs
                return@repeat
            }
        }
        delay = delay.coerceAtMost(maxDelayMs)

        // 可选随机抖动
        if (jitterEnabled && jitterFactor > 0.0) {
            val jitterRange = (delay * jitterFactor).toLong()
            val jitter = (-jitterRange..jitterRange).random()
            delay = (delay + jitter).coerceAtLeast(initialDelayMs)
        }

        return delay
    }
}

/**
 * 消息可靠性配置 (QoS / ACK)
 */
class QoSOptions {
    /** 是否启用 ACK 确认机制 */
    var enableAck: Boolean = true

    /** 等待 ACK 超时时间（毫秒），超时后自动重发 */
    var messageTimeoutMs: Long = 10_000L

    /** 单条消息最大重发次数 */
    var maxRetries: Int = 3

    /** 待发送队列最大容量 */
    var maxQueueSize: Int = 100

    /** 重连后是否自动重发队列中的消息 */
    var resendOnReconnect: Boolean = true
}
