package com.tencent.kuiklybase.websocket

import kotlin.system.getTimeMillis

/**
 * WebSocket 连接状态
 */
enum class WebSocketState {
    /** 未连接 */
    DISCONNECTED,
    /** 连接中 */
    CONNECTING,
    /** 已连接 */
    CONNECTED,
    /** 重连中 */
    RECONNECTING,
    /** 已关闭（主动关闭，不会重连） */
    CLOSED
}

/**
 * WebSocket 消息类型
 */
enum class WebSocketMessageType {
    /** 文本消息 */
    TEXT,
    /** 二进制消息（Base64 编码传输） */
    BINARY,
    /** 心跳 Ping */
    PING,
    /** 心跳 Pong */
    PONG,
    /** ACK 确认 */
    ACK,
    /** 系统消息（如连接/断开通知） */
    SYSTEM
}

/**
 * WebSocket 消息状态（用于消息可靠性保证）
 */
enum class WebSocketMessageStatus {
    /** 待发送（在队列中等待） */
    PENDING,
    /** 已发送（等待 ACK） */
    SENT,
    /** 已确认（收到服务端 ACK） */
    ACKED,
    /** 发送失败 */
    FAILED
}

/**
 * WebSocket 关闭原因
 */
enum class WebSocketCloseReason {
    /** 正常关闭 */
    NORMAL,
    /** 服务端关闭 */
    SERVER_CLOSED,
    /** 网络错误 */
    NETWORK_ERROR,
    /** 心跳超时 */
    HEARTBEAT_TIMEOUT,
    /** App 退到后台 */
    APP_BACKGROUND,
    /** 手动关闭 */
    MANUAL
}

/**
 * WebSocket 消息数据
 */
data class WebSocketMessage(
    /** 消息唯一 ID */
    val msgId: String,
    /** 消息内容 */
    val content: String,
    /** 消息类型 */
    val type: WebSocketMessageType = WebSocketMessageType.TEXT,
    /** 消息状态 */
    val status: WebSocketMessageStatus = WebSocketMessageStatus.PENDING,
    /** 时间戳 */
    val timestamp: Long = getTimeMillis(),
    /** 重试次数 */
    val retryCount: Int = 0,
    /** 扩展数据 */
    val extra: Map<String, String> = emptyMap()
)

/**
 * WebSocket 连接事件
 */
sealed class WebSocketEvent {
    /** 连接成功 */
    data class Connected(val url: String) : WebSocketEvent()
    /** 连接断开 */
    data class Disconnected(val reason: WebSocketCloseReason, val code: Int = 0, val message: String = "") : WebSocketEvent()
    /** 收到消息 */
    data class MessageReceived(val message: WebSocketMessage) : WebSocketEvent()
    /** 消息已确认 */
    data class MessageAcked(val msgId: String) : WebSocketEvent()
    /** 发生错误 */
    data class Error(val error: String, val throwable: Throwable? = null) : WebSocketEvent()
    /** 连接状态变化 */
    data class StateChanged(val oldState: WebSocketState, val newState: WebSocketState) : WebSocketEvent()
    /** 心跳事件 */
    data class Heartbeat(val type: HeartbeatType, val timestamp: Long = getTimeMillis()) : WebSocketEvent()
    /** 重连事件 */
    data class Reconnecting(val attempt: Int, val delayMs: Long) : WebSocketEvent()
}

/**
 * 心跳类型
 */
enum class HeartbeatType {
    PING_SENT,
    PONG_RECEIVED,
    TIMEOUT
}

/**
 * WebSocket 消息 ID 生成工具
 */
object WebSocketHelper {
    private var counter = 0L

    /**
     * 生成唯一消息 ID
     */
    fun generateMsgId(prefix: String = "ws"): String {
        return "${prefix}_${++counter}_${getTimeMillis()}"
    }

    /**
     * 创建文本消息
     */
    fun createTextMessage(content: String, extra: Map<String, String> = emptyMap()): WebSocketMessage {
        return WebSocketMessage(
            msgId = generateMsgId(),
            content = content,
            type = WebSocketMessageType.TEXT,
            extra = extra
        )
    }

    /**
     * 创建 ACK 消息
     */
    fun createAckMessage(originalMsgId: String): WebSocketMessage {
        return WebSocketMessage(
            msgId = generateMsgId("ack"),
            content = originalMsgId,
            type = WebSocketMessageType.ACK
        )
    }

    /**
     * 创建心跳 Ping 消息
     */
    fun createPingMessage(): WebSocketMessage {
        return WebSocketMessage(
            msgId = generateMsgId("ping"),
            content = "",
            type = WebSocketMessageType.PING
        )
    }
}
