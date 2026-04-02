package com.tencent.kuiklybase.websocket

import kotlin.system.getTimeMillis

/**
 * KuiklyWebsocket 核心管理器
 *
 * 封装 WebSocket 通信的完整生命周期管理，包含：
 * 1. 心跳机制（Ping-Pong）
 * 2. 断线自动重连（指数退避）
 * 3. App 生命周期感知
 * 4. 消息可靠性保证（ACK 机制 + 待发送队列）
 * 5. 强制 WSS 加密
 *
 * 使用方式：
 * ```kotlin
 * val manager = WebSocketManager()
 * manager.configure("wss://example.com/ws") {
 *     heartbeat {
 *         intervalMs = 15000L
 *         maxMissedPongs = 3
 *     }
 *     reconnect {
 *         enabled = true
 *         initialDelayMs = 2000L
 *         maxDelayMs = 60000L
 *     }
 *     qos {
 *         enableAck = true
 *         maxRetries = 3
 *     }
 *     onMessage = { msg -> println("收到: ${msg.content}") }
 * }
 * manager.connect()
 * ```
 */
class WebSocketManager {

    // ===== 状态 =====

    /** 当前连接状态 */
    var state: WebSocketState = WebSocketState.DISCONNECTED
        private set

    /** 当前配置 */
    var config: WebSocketConfig = WebSocketConfig()
        private set

    // ===== 内部状态 =====

    /** 待发送消息队列（ACK 机制使用） */
    private val pendingMessages = mutableListOf<WebSocketMessage>()

    /** 已发送但未确认的消息（msgId -> Message） */
    private val unackedMessages = mutableMapOf<String, WebSocketMessage>()

    /** 当前重连尝试次数 */
    private var reconnectAttempt = 0

    /** 连续丢失的 Pong 次数 */
    private var missedPongs = 0

    /** 上次收到 Pong 的时间戳 */
    private var lastPongTime: Long = 0L

    /** 心跳定时器 ID（由原生端维护） */
    private var heartbeatTimerId: String? = null

    /** 重连定时器 ID（由原生端维护） */
    private var reconnectTimerId: String? = null

    /** ACK 超时检查定时器 ID */
    private var ackCheckTimerId: String? = null

    /** 是否 App 在前台 */
    private var isAppForeground = true

    /** 是否主动关闭（主动关闭不触发重连） */
    private var isManualClose = false

    /** 事件监听器列表 */
    private val eventListeners = mutableListOf<(WebSocketEvent) -> Unit>()

    /** 原生端桥接接口（由原生 Module 注入） */
    var nativeBridge: WebSocketNativeBridge? = null

    // ===== 公开 API =====

    /**
     * 配置 WebSocket
     */
    fun configure(url: String, block: WebSocketConfig.() -> Unit = {}) {
        config = WebSocketConfig().apply {
            this.url = url
            block()
        }
        // 校验配置
        val errors = config.validate()
        if (errors.isNotEmpty()) {
            val errorMsg = "WebSocket 配置错误: ${errors.joinToString("; ")}"
            dispatchEvent(WebSocketEvent.Error(errorMsg))
        }
    }

    /**
     * 建立连接
     */
    fun connect() {
        if (state == WebSocketState.CONNECTED || state == WebSocketState.CONNECTING) {
            return
        }

        isManualClose = false
        reconnectAttempt = 0
        updateState(WebSocketState.CONNECTING)

        nativeBridge?.connect(config.url, config.headers, config.connectTimeoutMs)
    }

    /**
     * 断开连接（主动关闭，不触发重连）
     */
    fun disconnect(code: Int = 1000, reason: String = "Normal closure") {
        isManualClose = true
        stopHeartbeat()
        cancelReconnect()
        stopAckCheck()

        nativeBridge?.disconnect(code, reason)
        updateState(WebSocketState.CLOSED)
        dispatchEvent(WebSocketEvent.Disconnected(WebSocketCloseReason.MANUAL, code, reason))
    }

    /**
     * 发送文本消息
     *
     * @param content 消息内容
     * @param extra 扩展数据
     * @return 消息 ID（可用于追踪 ACK）
     */
    fun send(content: String, extra: Map<String, String> = emptyMap()): String {
        val message = WebSocketHelper.createTextMessage(content, extra)
        return sendMessage(message)
    }

    /**
     * 发送消息（带完整控制）
     */
    fun sendMessage(message: WebSocketMessage): String {
        if (config.qosOptions.enableAck) {
            // ACK 模式：加入待确认队列
            if (unackedMessages.size + pendingMessages.size >= config.qosOptions.maxQueueSize) {
                dispatchEvent(WebSocketEvent.Error("待发送队列已满（最大 ${config.qosOptions.maxQueueSize} 条）"))
                return message.msgId
            }

            if (state == WebSocketState.CONNECTED) {
                // 直接发送，加入未确认队列
                doSend(message)
                unackedMessages[message.msgId] = message.copy(status = WebSocketMessageStatus.SENT)
            } else {
                // 离线，加入待发送队列
                pendingMessages.add(message)
            }
        } else {
            // 非 ACK 模式：直接发送
            if (state == WebSocketState.CONNECTED) {
                doSend(message)
            } else {
                pendingMessages.add(message)
            }
        }

        return message.msgId
    }

    /**
     * 添加事件监听器
     */
    fun addEventListener(listener: (WebSocketEvent) -> Unit) {
        eventListeners.add(listener)
    }

    /**
     * 移除事件监听器
     */
    fun removeEventListener(listener: (WebSocketEvent) -> Unit) {
        eventListeners.remove(listener)
    }

    /**
     * 获取待发送队列大小
     */
    fun getPendingQueueSize(): Int = pendingMessages.size

    /**
     * 获取未确认消息数量
     */
    fun getUnackedCount(): Int = unackedMessages.size

    /**
     * 清空待发送队列
     */
    fun clearPendingQueue() {
        pendingMessages.clear()
    }

    // ===== 原生端回调（由 NativeBridge 调用） =====

    /**
     * 原生端通知：连接成功
     */
    fun onNativeConnected() {
        updateState(WebSocketState.CONNECTED)
        reconnectAttempt = 0
        missedPongs = 0
        lastPongTime = getTimeMillis()

        dispatchEvent(WebSocketEvent.Connected(config.url))
        config.onConnected?.invoke(config.url)

        // 启动心跳
        if (config.heartbeatOptions.enabled) {
            startHeartbeat()
        }

        // 启动 ACK 超时检查
        if (config.qosOptions.enableAck) {
            startAckCheck()
        }

        // 重发待发送队列中的消息
        resendPendingMessages()
    }

    /**
     * 原生端通知：连接断开
     */
    fun onNativeDisconnected(code: Int, reason: String) {
        stopHeartbeat()
        stopAckCheck()

        val closeReason = when {
            isManualClose -> WebSocketCloseReason.MANUAL
            code == 1000 -> WebSocketCloseReason.NORMAL
            code == 1001 -> WebSocketCloseReason.SERVER_CLOSED
            else -> WebSocketCloseReason.NETWORK_ERROR
        }

        dispatchEvent(WebSocketEvent.Disconnected(closeReason, code, reason))
        config.onDisconnected?.invoke(closeReason, code, reason)

        if (!isManualClose && state != WebSocketState.CLOSED) {
            updateState(WebSocketState.DISCONNECTED)
            // 触发重连
            scheduleReconnect()
        }
    }

    /**
     * 原生端通知：收到消息
     */
    fun onNativeMessage(data: String) {
        val message = parseMessage(data)

        when (message.type) {
            WebSocketMessageType.PONG -> {
                // 收到 Pong，重置心跳计数
                missedPongs = 0
                lastPongTime = getTimeMillis()
                dispatchEvent(WebSocketEvent.Heartbeat(HeartbeatType.PONG_RECEIVED))
                config.onHeartbeat?.invoke(HeartbeatType.PONG_RECEIVED)
            }
            WebSocketMessageType.ACK -> {
                // 收到 ACK，从未确认队列移除
                val ackedMsgId = message.content
                unackedMessages.remove(ackedMsgId)
                dispatchEvent(WebSocketEvent.MessageAcked(ackedMsgId))
                config.onMessageAcked?.invoke(ackedMsgId)
            }
            else -> {
                // 业务消息
                dispatchEvent(WebSocketEvent.MessageReceived(message))
                config.onMessage?.invoke(message)

                // 如果启用 ACK，发送确认
                if (config.qosOptions.enableAck && message.type == WebSocketMessageType.TEXT) {
                    val ackMsg = WebSocketHelper.createAckMessage(message.msgId)
                    doSend(ackMsg)
                }
            }
        }
    }

    /**
     * 原生端通知：发生错误
     */
    fun onNativeError(error: String) {
        dispatchEvent(WebSocketEvent.Error(error))
        config.onError?.invoke(error)

        if (state == WebSocketState.CONNECTING || state == WebSocketState.CONNECTED) {
            updateState(WebSocketState.DISCONNECTED)
            if (!isManualClose) {
                scheduleReconnect()
            }
        }
    }

    // ===== App 生命周期感知 =====

    /**
     * App 进入后台
     * - 断开 WebSocket，停止心跳（节省电量）
     * - 业务方应依赖系统推送通知（APNs/华为/小米推送）
     */
    fun onAppBackground() {
        if (!config.lifecycleAware) return

        isAppForeground = false
        stopHeartbeat()
        cancelReconnect()
        stopAckCheck()

        if (state == WebSocketState.CONNECTED) {
            // 不设置 isManualClose，以便回前台时能重连
            nativeBridge?.disconnect(1000, "App entered background")
            updateState(WebSocketState.DISCONNECTED)
            dispatchEvent(
                WebSocketEvent.Disconnected(
                    WebSocketCloseReason.APP_BACKGROUND,
                    1000,
                    "App entered background"
                )
            )
        }
    }

    /**
     * App 回到前台
     * - 立即触发 WebSocket 重连
     * - 连接成功后拉取离线期间丢失的消息
     */
    fun onAppForeground() {
        if (!config.lifecycleAware) return

        isAppForeground = true

        if (state == WebSocketState.DISCONNECTED && !isManualClose) {
            reconnectAttempt = 0 // 回前台重置重连计数
            updateState(WebSocketState.RECONNECTING)
            nativeBridge?.connect(config.url, config.headers, config.connectTimeoutMs)

            // 连接成功后会在 onNativeConnected 中触发离线消息拉取
        }
    }

    /**
     * 销毁管理器，释放资源
     */
    fun destroy() {
        disconnect()
        eventListeners.clear()
        pendingMessages.clear()
        unackedMessages.clear()
        nativeBridge = null
    }

    // ===== 心跳机制 =====

    /**
     * 启动心跳定时器
     */
    private fun startHeartbeat() {
        stopHeartbeat()
        missedPongs = 0
        lastPongTime = getTimeMillis()

        val intervalMs = config.heartbeatOptions.intervalMs
        heartbeatTimerId = WebSocketHelper.generateMsgId("hb_timer")

        nativeBridge?.startTimer(heartbeatTimerId!!, intervalMs, true) {
            onHeartbeatTick()
        }
    }

    /**
     * 停止心跳定时器
     */
    private fun stopHeartbeat() {
        heartbeatTimerId?.let {
            nativeBridge?.stopTimer(it)
            heartbeatTimerId = null
        }
    }

    /**
     * 心跳 tick 处理
     */
    private fun onHeartbeatTick() {
        if (state != WebSocketState.CONNECTED) return

        // 检查是否超过最大丢失次数
        missedPongs++
        if (missedPongs > config.heartbeatOptions.maxMissedPongs) {
            // 心跳超时，连接已死
            dispatchEvent(WebSocketEvent.Heartbeat(HeartbeatType.TIMEOUT))
            config.onHeartbeat?.invoke(HeartbeatType.TIMEOUT)
            stopHeartbeat()

            // 主动断开并触发重连
            nativeBridge?.disconnect(1001, "Heartbeat timeout")
            updateState(WebSocketState.DISCONNECTED)
            dispatchEvent(
                WebSocketEvent.Disconnected(
                    WebSocketCloseReason.HEARTBEAT_TIMEOUT,
                    1001,
                    "Heartbeat timeout: missed ${missedPongs} pongs"
                )
            )
            scheduleReconnect()
            return
        }

        // 发送 Ping
        val pingMsg = WebSocketHelper.createPingMessage()
        doSend(pingMsg)
        dispatchEvent(WebSocketEvent.Heartbeat(HeartbeatType.PING_SENT))
        config.onHeartbeat?.invoke(HeartbeatType.PING_SENT)
    }

    // ===== 断线重连（指数退避） =====

    /**
     * 调度重连
     */
    private fun scheduleReconnect() {
        if (!config.reconnectOptions.enabled) return
        if (isManualClose) return
        if (!isAppForeground && config.lifecycleAware) return
        if (reconnectAttempt >= config.reconnectOptions.maxAttempts) {
            dispatchEvent(WebSocketEvent.Error("重连次数已达上限（${config.reconnectOptions.maxAttempts}）"))
            return
        }

        reconnectAttempt++
        val delayMs = config.reconnectOptions.calculateDelay(reconnectAttempt)

        updateState(WebSocketState.RECONNECTING)
        dispatchEvent(WebSocketEvent.Reconnecting(reconnectAttempt, delayMs))
        config.onReconnecting?.invoke(reconnectAttempt, delayMs)

        reconnectTimerId = WebSocketHelper.generateMsgId("rc_timer")
        nativeBridge?.startTimer(reconnectTimerId!!, delayMs, false) {
            doReconnect()
        }
    }

    /**
     * 取消重连
     */
    private fun cancelReconnect() {
        reconnectTimerId?.let {
            nativeBridge?.stopTimer(it)
            reconnectTimerId = null
        }
    }

    /**
     * 执行重连
     */
    private fun doReconnect() {
        if (state == WebSocketState.CONNECTED) return
        if (isManualClose) return

        updateState(WebSocketState.CONNECTING)
        nativeBridge?.connect(config.url, config.headers, config.connectTimeoutMs)
    }

    // ===== ACK 消息可靠性 =====

    /**
     * 启动 ACK 超时检查定时器
     */
    private fun startAckCheck() {
        if (!config.qosOptions.enableAck) return
        stopAckCheck()

        ackCheckTimerId = WebSocketHelper.generateMsgId("ack_timer")
        // 每隔 messageTimeoutMs / 2 检查一次
        val checkInterval = config.qosOptions.messageTimeoutMs / 2
        nativeBridge?.startTimer(ackCheckTimerId!!, checkInterval, true) {
            checkAckTimeouts()
        }
    }

    /**
     * 停止 ACK 超时检查
     */
    private fun stopAckCheck() {
        ackCheckTimerId?.let {
            nativeBridge?.stopTimer(it)
            ackCheckTimerId = null
        }
    }

    /**
     * 检查未确认消息是否超时
     */
    private fun checkAckTimeouts() {
        if (state != WebSocketState.CONNECTED) return

        val now = getTimeMillis()
        val timeoutMs = config.qosOptions.messageTimeoutMs
        val maxRetries = config.qosOptions.maxRetries

        val timedOutIds = mutableListOf<String>()
        for ((msgId, message) in unackedMessages) {
            if (now - message.timestamp > timeoutMs) {
                if (message.retryCount < maxRetries) {
                    // 重发
                    val retryMessage = message.copy(
                        retryCount = message.retryCount + 1,
                        timestamp = now
                    )
                    unackedMessages[msgId] = retryMessage
                    doSend(retryMessage)
                } else {
                    // 超过最大重试次数，标记失败
                    timedOutIds.add(msgId)
                    dispatchEvent(
                        WebSocketEvent.Error("消息 $msgId 发送失败：ACK 超时，已重试 $maxRetries 次")
                    )
                }
            }
        }
        timedOutIds.forEach { unackedMessages.remove(it) }
    }

    /**
     * 重发待发送队列中的消息
     */
    private fun resendPendingMessages() {
        if (state != WebSocketState.CONNECTED) return

        val messagesToSend = pendingMessages.toList()
        pendingMessages.clear()

        for (message in messagesToSend) {
            sendMessage(message)
        }

        // 重发未确认的消息
        if (config.qosOptions.enableAck && config.qosOptions.resendOnReconnect) {
            val unacked = unackedMessages.values.toList()
            for (message in unacked) {
                doSend(message)
            }
        }

        // 连接成功后拉取离线消息
        if (config.fetchOfflineOnResume) {
            config.onFetchOfflineMessages?.invoke()
        }
    }

    // ===== 内部工具 =====

    /**
     * 实际发送消息到原生端
     */
    private fun doSend(message: WebSocketMessage) {
        val payload = serializeMessage(message)
        nativeBridge?.send(payload)
    }

    /**
     * 更新连接状态
     */
    private fun updateState(newState: WebSocketState) {
        val oldState = state
        if (oldState != newState) {
            state = newState
            dispatchEvent(WebSocketEvent.StateChanged(oldState, newState))
            config.onStateChanged?.invoke(oldState, newState)
        }
    }

    /**
     * 分发事件到所有监听器
     */
    private fun dispatchEvent(event: WebSocketEvent) {
        for (listener in eventListeners) {
            try {
                listener(event)
            } catch (e: Exception) {
                // 忽略监听器异常，避免影响核心逻辑
            }
        }
    }

    /**
     * 序列化消息为 JSON 字符串（简单实现）
     */
    private fun serializeMessage(message: WebSocketMessage): String {
        val extraStr = if (message.extra.isNotEmpty()) {
            message.extra.entries.joinToString(",") { "\"${it.key}\":\"${it.value}\"" }
        } else ""

        return buildString {
            append("{")
            append("\"msgId\":\"${message.msgId}\"")
            append(",\"content\":\"${escapeJson(message.content)}\"")
            append(",\"type\":\"${message.type.name}\"")
            append(",\"timestamp\":${message.timestamp}")
            if (extraStr.isNotEmpty()) {
                append(",\"extra\":{$extraStr}")
            }
            append("}")
        }
    }

    /**
     * 解析原生端传来的消息
     */
    private fun parseMessage(data: String): WebSocketMessage {
        // 尝试解析 JSON 格式
        return try {
            val msgId = extractJsonString(data, "msgId") ?: WebSocketHelper.generateMsgId("recv")
            val content = extractJsonString(data, "content") ?: data
            val typeStr = extractJsonString(data, "type")
            val type = try {
                typeStr?.let { WebSocketMessageType.valueOf(it) }
            } catch (e: Exception) {
                null
            } ?: WebSocketMessageType.TEXT

            WebSocketMessage(
                msgId = msgId,
                content = content,
                type = type,
                status = WebSocketMessageStatus.ACKED,
                timestamp = getTimeMillis()
            )
        } catch (e: Exception) {
            // 非 JSON 格式，当做纯文本消息
            WebSocketMessage(
                msgId = WebSocketHelper.generateMsgId("recv"),
                content = data,
                type = WebSocketMessageType.TEXT,
                status = WebSocketMessageStatus.ACKED,
                timestamp = getTimeMillis()
            )
        }
    }

    /**
     * 简单的 JSON 字符串提取
     */
    private fun extractJsonString(json: String, key: String): String? {
        val pattern = "\"$key\":\"([^\"]*)\""
        val regex = Regex(pattern)
        return regex.find(json)?.groupValues?.getOrNull(1)
    }

    /**
     * JSON 字符串转义
     */
    private fun escapeJson(str: String): String {
        return str.replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("\t", "\\t")
    }
}
