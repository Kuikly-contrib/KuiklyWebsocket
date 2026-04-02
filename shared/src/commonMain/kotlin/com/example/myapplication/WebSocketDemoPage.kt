package com.example.myapplication

import com.tencent.kuikly.core.annotations.Page
import com.tencent.kuikly.core.base.*
import com.tencent.kuikly.core.reactive.handler.*
import com.tencent.kuikly.core.views.*
import com.tencent.kuikly.core.views.compose.Button
import com.example.myapplication.base.BasePager
import com.tencent.kuiklybase.websocket.*

/**
 * WebSocket Demo 页面
 *
 * 演示 KuiklyWebsocket 组件的 5 大核心功能：
 * 1. 心跳机制（Ping-Pong）
 * 2. 断线自动重连（指数退避）
 * 3. App 生命周期感知
 * 4. 消息可靠性保证（ACK）
 * 5. 强制 WSS 加密
 */
@Page("websocket_demo", supportInLocal = true)
internal class WebSocketDemoPage : BasePager() {

    // ===== 响应式状态 =====
    var connectionState by observable("未连接")
    var messageLog by observable("")
    var inputText by observable("")
    var heartbeatInfo by observable("心跳: 未启动")
    var reconnectInfo by observable("重连: 未触发")
    var queueInfo by observable("队列: 待发送 0 / 未确认 0")

    // ===== WebSocket 管理器 =====
    private val wsManager = WebSocketManager()

    // ===== Demo 配置 =====
    private val wsUrl = "wss://echo.websocket.org" // 公开的 WebSocket 测试服务器

    override fun created() {
        super.created()
        setupWebSocket()
    }

    private fun setupWebSocket() {
        wsManager.configure(wsUrl) {
            // 1. 心跳配置
            heartbeat {
                enabled = true
                intervalMs = 15_000L        // 15 秒发送一次 Ping
                timeoutMs = 5_000L          // 5 秒等待 Pong
                maxMissedPongs = 3           // 连续丢失 3 次 Pong 断开
            }

            // 2. 断线重连配置（指数退避）
            reconnect {
                enabled = true
                initialDelayMs = 2_000L     // 第 1 次：2 秒
                maxDelayMs = 60_000L        // 最大：60 秒
                backoffMultiplier = 2.0     // 每次翻倍
                jitterEnabled = true        // 随机抖动
                maxAttempts = 10            // 最多重连 10 次
            }

            // 3. 生命周期感知
            lifecycleAware = true
            fetchOfflineOnResume = true

            // 4. 消息可靠性（ACK）
            qos {
                enableAck = true
                messageTimeoutMs = 10_000L  // ACK 等待 10 秒
                maxRetries = 3              // 最多重发 3 次
                maxQueueSize = 100          // 队列最大 100 条
                resendOnReconnect = true    // 重连后自动重发
            }

            // 5. 强制 WSS
            // url 已经使用 wss://，配置校验会自动检查

            // 事件回调
            onConnected = { url ->
                connectionState = "已连接"
                appendLog("[连接] 成功连接到: $url")
            }

            onDisconnected = { reason, code, msg ->
                connectionState = "已断开 ($reason)"
                appendLog("[断开] 原因: $reason, code=$code, msg=$msg")
            }

            onMessage = { message ->
                appendLog("[收到] ${message.content}")
                updateQueueInfo()
            }

            onError = { error ->
                appendLog("[错误] $error")
            }

            onStateChanged = { oldState, newState ->
                connectionState = getStateText(newState)
            }

            onReconnecting = { attempt, delay ->
                reconnectInfo = "重连: 第 ${attempt} 次, 延迟 ${delay / 1000}s"
                appendLog("[重连] 第 ${attempt} 次重连，延迟 ${delay}ms")
            }

            onMessageAcked = { msgId ->
                appendLog("[ACK] 消息已确认: $msgId")
                updateQueueInfo()
            }

            onHeartbeat = { type ->
                heartbeatInfo = when (type) {
                    HeartbeatType.PING_SENT -> "心跳: Ping 已发送"
                    HeartbeatType.PONG_RECEIVED -> "心跳: Pong 已收到"
                    HeartbeatType.TIMEOUT -> "心跳: 超时!"
                }
            }

            onFetchOfflineMessages = {
                appendLog("[离线] 拉取离线消息...")
            }
        }
    }

    override fun body(): ViewBuilder {
        val ctx = this
        return {
            attr {
                backgroundColor(Color.WHITE)
            }

            // 导航栏
            View {
                attr {
                    paddingTop(pagerData.statusBarHeight)
                    backgroundColor(Color(0xFF4F8FFF))
                }
                View {
                    attr {
                        height(44f)
                        allCenter()
                    }
                    Text {
                        attr {
                            text("KuiklyWebsocket Demo")
                            fontSize(17f)
                            fontWeightBold()
                            color(Color.WHITE)
                        }
                    }
                }
            }

            Scroll {
                attr {
                    flex(1f)
                }

                View {
                    attr {
                        padding(16f)
                    }

                    // === 连接状态区域 ===
                    SectionView("连接状态") {
                        StatusRow("状态", { ctx.connectionState })
                        StatusRow("心跳", { ctx.heartbeatInfo })
                        StatusRow("重连", { ctx.reconnectInfo })
                        StatusRow("队列", { ctx.queueInfo })
                    }

                    // === 操作按钮区域 ===
                    SectionView("操作") {
                        View {
                            attr {
                                flexDirectionRow()
                                flexWrap(FlexWrap.WRAP)
                            }
                            ActionButton("连接", 0xFF4CAF50) {
                                ctx.wsManager.connect()
                                ctx.appendLog("[操作] 连接...")
                            }
                            ActionButton("断开", 0xFFF44336) {
                                ctx.wsManager.disconnect()
                                ctx.appendLog("[操作] 断开连接")
                            }
                            ActionButton("模拟后台", 0xFFFF9800) {
                                ctx.wsManager.onAppBackground()
                                ctx.appendLog("[生命周期] App 进入后台")
                            }
                            ActionButton("模拟前台", 0xFF2196F3) {
                                ctx.wsManager.onAppForeground()
                                ctx.appendLog("[生命周期] App 回到前台")
                            }
                            ActionButton("清空队列", 0xFF9E9E9E) {
                                ctx.wsManager.clearPendingQueue()
                                ctx.updateQueueInfo()
                                ctx.appendLog("[操作] 清空待发送队列")
                            }
                        }
                    }

                    // === 发送消息区域 ===
                    SectionView("发送消息") {
                        View {
                            attr {
                                flexDirectionRow()
                                alignItemsCenter()
                            }
                            View {
                                attr {
                                    flex(1f)
                                    height(40f)
                                    borderWidth(1f)
                                    borderColor(Color(0xFFDDDDDD))
                                    borderRadius(8f)
                                }
                                Input {
                                    attr {
                                        flex(1f)
                                        fontSize(14f)
                                        marginLeft(8f)
                                        marginRight(8f)
                                        placeholder("输入消息内容...")
                                    }
                                    event {
                                        textDidChange {
                                            ctx.inputText = it.text
                                        }
                                    }
                                }
                            }
                            ActionButton("发送", 0xFF4F8FFF) {
                                if (ctx.inputText.isNotEmpty()) {
                                    val msgId = ctx.wsManager.send(ctx.inputText)
                                    ctx.appendLog("[发送] ${ctx.inputText} (msgId=$msgId)")
                                    ctx.updateQueueInfo()
                                }
                            }
                        }
                    }

                    // === 配置信息区域 ===
                    SectionView("当前配置") {
                        ConfigRow("URL", wsUrl)
                        ConfigRow("协议", "WSS (TLS/SSL 加密)")
                        ConfigRow("心跳间隔", "${ctx.wsManager.config.heartbeatOptions.intervalMs / 1000}s")
                        ConfigRow("最大丢失 Pong", "${ctx.wsManager.config.heartbeatOptions.maxMissedPongs} 次")
                        ConfigRow("重连策略", "指数退避 (2s → 4s → 8s → ... → 60s)")
                        ConfigRow("ACK 机制", if (ctx.wsManager.config.qosOptions.enableAck) "启用" else "禁用")
                        ConfigRow("生命周期感知", if (ctx.wsManager.config.lifecycleAware) "启用" else "禁用")
                    }

                    // === 日志区域 ===
                    SectionView("消息日志") {
                        View {
                            attr {
                                width(pagerData.pageViewWidth - 64f)
                                minHeight(200f)
                                backgroundColor(Color(0xFFF5F5F5))
                                borderRadius(8f)
                                padding(8f)
                            }
                            Text {
                                attr {
                                    text({ ctx.messageLog })
                                    fontSize(11f)
                                    color(Color(0xFF666666))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // ===== 辅助方法 =====

    private fun appendLog(text: String) {
        val timestamp = kotlin.system.getTimeMillis()
        val time = formatTime(timestamp)
        messageLog = "[$time] $text\n$messageLog"
        // 限制日志长度
        if (messageLog.length > 5000) {
            messageLog = messageLog.substring(0, 5000)
        }
    }

    private fun updateQueueInfo() {
        queueInfo = "队列: 待发送 ${wsManager.getPendingQueueSize()} / 未确认 ${wsManager.getUnackedCount()}"
    }

    private fun getStateText(state: WebSocketState): String {
        return when (state) {
            WebSocketState.CONNECTED -> "已连接"
            WebSocketState.CONNECTING -> "连接中..."
            WebSocketState.RECONNECTING -> "重连中..."
            WebSocketState.DISCONNECTED -> "已断开"
            WebSocketState.CLOSED -> "已关闭"
        }
    }

    private fun formatTime(timestamp: Long): String {
        val seconds = (timestamp / 1000) % 60
        val minutes = (timestamp / 60000) % 60
        val hours = (timestamp / 3600000) % 24
        return "${hours.toString().padStart(2, '0')}:${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"
    }

    override fun pageDidDisappear() {
        super.pageDidDisappear()
        wsManager.destroy()
    }
}

// ===== Demo UI 辅助组件 =====

/**
 * 区块标题组件
 */
private fun ViewContainer<*, *>.SectionView(
    title: String,
    content: ViewContainer<*, *>.() -> Unit
) {
    View {
        attr {
            marginBottom(16f)
        }
        Text {
            attr {
                text(title)
                fontSize(16f)
                fontWeightBold()
                color(Color(0xFF333333))
                marginBottom(8f)
            }
        }
        View {
            attr {
                padding(12f)
                backgroundColor(Color(0xFFFAFAFA))
                borderRadius(8f)
                borderWidth(1f)
                borderColor(Color(0xFFEEEEEE))
            }
            content()
        }
    }
}

/**
 * 状态信息行
 */
private fun ViewContainer<*, *>.StatusRow(
    label: String,
    value: () -> String
) {
    View {
        attr {
            flexDirectionRow()
            marginBottom(4f)
        }
        Text {
            attr {
                text("$label: ")
                fontSize(13f)
                fontWeightBold()
                color(Color(0xFF666666))
                width(50f)
            }
        }
        Text {
            attr {
                text(value)
                fontSize(13f)
                color(Color(0xFF333333))
            }
        }
    }
}

/**
 * 配置信息行
 */
private fun ViewContainer<*, *>.ConfigRow(
    label: String,
    value: String
) {
    View {
        attr {
            flexDirectionRow()
            marginBottom(4f)
        }
        Text {
            attr {
                text("$label: ")
                fontSize(12f)
                color(Color(0xFF999999))
            }
        }
        Text {
            attr {
                text(value)
                fontSize(12f)
                color(Color(0xFF666666))
            }
        }
    }
}

/**
 * 操作按钮
 */
private fun ViewContainer<*, *>.ActionButton(
    title: String,
    bgColor: Long,
    onClick: () -> Unit
) {
    Button {
        attr {
            height(36f)
            minWidth(70f)
            borderRadius(18f)
            backgroundColor(Color(bgColor))
            margin(4f)
            paddingLeft(16f)
            paddingRight(16f)

            titleAttr {
                text(title)
                fontSize(13f)
                color(Color.WHITE)
            }
        }
        event {
            click {
                onClick()
            }
        }
    }
}
