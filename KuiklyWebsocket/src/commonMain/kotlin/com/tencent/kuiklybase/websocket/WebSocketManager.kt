package com.tencent.kuiklybase.websocket


/**
 * KuiklyWebsocket 核心管理器
 *
 * 封装 WebSocket 通信的完整生命周期管理，包含：
 * 1. 心跳机制（Ping-Pong + 单次 Pong 精确超时检测）
 * 2. 断线自动重连（指数退避）
 * 3. App 生命周期感知
 * 4. 消息可靠性保证（ACK 机制 + 待发送队列）
 * 5. 强制 WSS 加密
 * 6. 网络状态主动防御（Wi-Fi ↔ 蜂窝切换瞬间重连）
 * 7. 消息去重（接收端 msgId 幂等性检查）
 *
 * 使用方式：
 * ```kotlin
 * val manager = WebSocketManager()
 * manager.configure("wss://example.com/ws") {
 *     heartbeat {
 *         intervalMs = 15000L
 *         timeoutMs = 5000L   // 单次 Pong 超时
 *         maxMissedPongs = 3
 *         pingPayload = ""    // 自定义 Ping 内容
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

    /** 是否正在等待 Pong 回复（发送 Ping 后置 true，收到 Pong 后置 false） */
    private var waitingForPong = false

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

    // ===== 网络状态感知（P0-1） =====

    /** 当前网络是否可用 */
    private var isNetworkAvailable = true

    /** 当前网络类型（"wifi" / "cellular" / "ethernet" / "unknown" / "none"） */
    private var currentNetworkType: String = "unknown"

    /** 是否已注册网络监听 */
    private var isNetworkListenerRegistered = false

    // ===== 消息去重缓存（P0-2） =====

    /** 已接收消息 ID 缓存（用于去重） */
    private val receivedMsgIds = LinkedHashSet<String>()

    /** 已接收消息 ID 对应的接收顺序（用于 LRU 淘汰） */

    /** 去重缓存最大容量 */
    private val DEDUP_CACHE_MAX_SIZE = 1000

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

        // 启动网络状态监听
        startNetworkListener()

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
        stopNetworkListener()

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
        waitingForPong = false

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
                waitingForPong = false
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
                // === 消息去重检查（P0-2）===
                if (isDuplicateMessage(message.msgId)) {
                    dispatchEvent(WebSocketEvent.DuplicateMessage(message.msgId))
                    // 即使是重复消息，仍然需要回复 ACK（服务端可能没收到上次的 ACK）
                    if (config.qosOptions.enableAck && message.type == WebSocketMessageType.TEXT) {
                        val ackMsg = WebSocketHelper.createAckMessage(message.msgId)
                        doSend(ackMsg)
                    }
                    return
                }

                // 记录已接收的 msgId
                recordReceivedMsgId(message.msgId)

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
        stopNetworkListener()
        eventListeners.clear()
        pendingMessages.clear()
        unackedMessages.clear()
        receivedMsgIds.clear()
        nativeBridge = null
    }

    // ===== 心跳机制 =====

    /**
     * 启动心跳定时器
     */
    private fun startHeartbeat() {
        stopHeartbeat()
        missedPongs = 0
        waitingForPong = false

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

        // 如果上次发了 Ping 且到本轮 tick 仍未收到 Pong，计为一次丢失
        if (waitingForPong) {
            missedPongs++
        }

        // 检查是否超过最大丢失次数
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
        val pingMsg = WebSocketHelper.createPingMessage(config.heartbeatOptions.pingPayload)
        waitingForPong = true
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
     * 检查未确认消息是否超时（基于轮次计数）
     *
     * 每轮检查 tick 将 checkRound +1，当 checkRound 达到阈值时视为超时。
     * 阈值 = timeoutMs / checkInterval，即 ACK 超时时间对应的检查轮数。
     */
    private fun checkAckTimeouts() {
        if (state != WebSocketState.CONNECTED) return

        val maxRetries = config.qosOptions.maxRetries
        // 超时轮次阈值：timeoutMs / (timeoutMs / 2) = 2 轮
        val timeoutRounds = 2

        val timedOutIds = mutableListOf<String>()
        for ((msgId, message) in unackedMessages) {
            val newRound = message.checkRound + 1
            if (newRound >= timeoutRounds) {
                if (message.retryCount < maxRetries) {
                    // 重发，重置轮次计数
                    val retryMessage = message.copy(
                        retryCount = message.retryCount + 1,
                        checkRound = 0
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
            } else {
                // 轮次 +1
                unackedMessages[msgId] = message.copy(checkRound = newRound)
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
                status = WebSocketMessageStatus.ACKED
            )
        } catch (e: Exception) {
            // 非 JSON 格式，当做纯文本消息
            WebSocketMessage(
                msgId = WebSocketHelper.generateMsgId("recv"),
                content = data,
                type = WebSocketMessageType.TEXT,
                status = WebSocketMessageStatus.ACKED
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

    // ===== 网络状态主动防御（P0-1） =====

    /**
     * 启动网络状态监听
     *
     * 监听系统网络变化（Wi-Fi ↔ 蜂窝切换、网络断开/恢复），
     * 在检测到网络变化时主动断开旧连接并立即发起新连接，
     * 不必等待心跳超时（通常需要 45s+），实现秒级重连。
     */
    private fun startNetworkListener() {
        if (isNetworkListenerRegistered) return

        nativeBridge?.registerNetworkListener { isAvailable, networkType ->
            onNetworkChanged(isAvailable, networkType)
        }
        isNetworkListenerRegistered = true
    }

    /**
     * 停止网络状态监听
     */
    private fun stopNetworkListener() {
        if (!isNetworkListenerRegistered) return

        nativeBridge?.unregisterNetworkListener()
        isNetworkListenerRegistered = false
    }

    /**
     * 网络状态变化回调
     *
     * 核心策略：
     * 1. 网络从可用变为不可用 → 立即停止心跳和重连定时器（避免无效重试浪费电量）
     * 2. 网络从不可用变为可用 → 立即发起重连（0 延迟）
     * 3. 网络类型切换（如 Wi-Fi → 蜂窝）且连接中 → 主动断开旧连接，立即重连
     *    （因为底层 TCP 连接已失效，不断开的话心跳超时才能发现，延迟 45s+）
     */
    fun onNetworkChanged(isAvailable: Boolean, networkType: String) {
        val previousAvailable = isNetworkAvailable
        val previousType = currentNetworkType

        isNetworkAvailable = isAvailable
        currentNetworkType = networkType

        // 派发网络变化事件
        dispatchEvent(WebSocketEvent.NetworkChanged(isAvailable, networkType))

        // 主动关闭的连接不处理
        if (isManualClose) return

        // App 在后台时不处理
        if (!isAppForeground && config.lifecycleAware) return

        when {
            // 情况 1：网络恢复（从不可用变为可用）
            !previousAvailable && isAvailable -> {
                // 如果当前断开或重连中，立即发起重连（跳过指数退避延迟）
                if (state == WebSocketState.DISCONNECTED || state == WebSocketState.RECONNECTING) {
                    cancelReconnect()  // 取消正在等待的重连定时器
                    reconnectAttempt = 0  // 重置重连计数
                    updateState(WebSocketState.CONNECTING)
                    nativeBridge?.connect(config.url, config.headers, config.connectTimeoutMs)
                }
            }

            // 情况 2：网络类型切换（如 Wi-Fi ↔ 蜂窝），且当前处于连接状态
            isAvailable && previousAvailable
                && previousType != networkType
                && previousType != "unknown"
                && state == WebSocketState.CONNECTED -> {
                // 旧的 TCP 连接已经废了，主动断开并立即重连
                stopHeartbeat()
                stopAckCheck()
                nativeBridge?.disconnect(1001, "Network switched: $previousType -> $networkType")

                dispatchEvent(
                    WebSocketEvent.Disconnected(
                        WebSocketCloseReason.NETWORK_SWITCH,
                        1001,
                        "Network switched: $previousType -> $networkType"
                    )
                )

                // 立即重连（0 延迟，不走指数退避）
                reconnectAttempt = 0
                updateState(WebSocketState.CONNECTING)
                nativeBridge?.connect(config.url, config.headers, config.connectTimeoutMs)
            }

            // 情况 3：网络完全断开
            !isAvailable -> {
                // 停止无效的心跳和重连定时器（节省电量）
                stopHeartbeat()
                cancelReconnect()
                stopAckCheck()

                if (state == WebSocketState.CONNECTED || state == WebSocketState.CONNECTING) {
                    updateState(WebSocketState.DISCONNECTED)
                    dispatchEvent(
                        WebSocketEvent.Disconnected(
                            WebSocketCloseReason.NETWORK_ERROR,
                            0,
                            "Network unavailable"
                        )
                    )
                }
                // 不调度重连——等网络恢复时再重连（情况 1 会处理）
            }
        }
    }

    // ===== 消息去重（P0-2） =====

    /**
     * 检查消息是否重复
     *
     * @param msgId 消息唯一 ID
     * @return true 表示是重复消息，应丢弃
     */
    private fun isDuplicateMessage(msgId: String): Boolean {
        return receivedMsgIds.contains(msgId)
    }

    /**
     * 记录已接收的消息 ID
     *
     * 使用 LinkedHashSet 保证插入顺序，当超过最大容量时移除最早的条目（LRU 策略）。
     */
    private fun recordReceivedMsgId(msgId: String) {
        // 容量上限保护：移除最早的条目（LRU 策略）
        while (receivedMsgIds.size >= DEDUP_CACHE_MAX_SIZE) {
            val oldest = receivedMsgIds.first()
            receivedMsgIds.remove(oldest)
        }

        receivedMsgIds.add(msgId)
    }


}
