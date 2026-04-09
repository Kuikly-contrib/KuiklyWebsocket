package com.example.myapplication

import com.tencent.kuikly.core.annotations.Page
import com.tencent.kuikly.core.base.*
import com.tencent.kuikly.core.reactive.handler.*
import com.tencent.kuikly.core.module.Module
import com.tencent.kuikly.core.views.*
import com.tencent.kuikly.core.views.compose.Button
import com.example.myapplication.base.BasePager
import com.tencent.kuiklybase.websocket.WebSocketModule
import com.tencent.kuiklybase.websocket.WebSocketState
import com.tencent.kuiklybase.websocket.HeartbeatType

/**
 * WebSocket Demo 页面
 *
 * 演示 KuiklyWebsocket 组件的 4 大核心功能：
 * 1. 心跳机制（Ping-Pong 保活）
 * 2. 断线自动重连（指数退避）
 * 3. App 生命周期感知
 * 4. 网络状态主动防御
 */
@Page("router", supportInLocal = true)
internal class WebSocketDemoPage : BasePager() {

    // ===== 响应式状态 =====
    var connectionState by observable("未连接")
    var messageLog by observable("")
    var inputText by observable("")
    var heartbeatInfo by observable("心跳: 未启动")
    var reconnectInfo by observable("重连: 未触发")

    // ===== WebSocket Module =====
    private lateinit var wsModule: WebSocketModule
    private val wsManager get() = wsModule.manager

    // ===== Demo 配置 =====
    private val wsUrl = "wss://ws.postman-echo.com/raw"

    override fun createExternalModules(): Map<String, Module>? {
        return mapOf(
            WebSocketModule.MODULE_NAME to WebSocketModule()
        )
    }

    override fun created() {
        super.created()
        wsModule = acquireModule(WebSocketModule.MODULE_NAME)
        wsModule.ensureBridge()
        setupWebSocket()
    }

    private fun setupWebSocket() {
        wsManager.configure(wsUrl) {
            // 1. 心跳配置
            heartbeat {
                enabled = true
                intervalMs = 15_000L
                maxMissedPongs = 3
                pingPayload = "ping"
            }

            // 2. 断线重连配置（指数退避）
            reconnect {
                enabled = true
                initialDelayMs = 2_000L
                maxDelayMs = 60_000L
                backoffMultiplier = 2.0
                jitterEnabled = true
                maxAttempts = 10
            }

            // 3. 生命周期感知
            lifecycleAware = true

            // 事件回调
            onConnected = { url ->
                connectionState = "已连接"
                appendLog("[连接] 成功连接到: $url")
            }

            onDisconnected = { reason, code, msg ->
                connectionState = "已断开 ($reason)"
                appendLog("[断开] 原因: $reason, code=$code, msg=$msg")
            }

            onMessage = { data ->
                appendLog("[收到文本] $data")
            }

            onBinaryMessage = { bytes ->
                appendLog("[收到二进制] ${bytes.size} 字节: ${bytes.joinToString(",") { (it.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0') }}")
            }

            onError = { error ->
                appendLog("[错误] $error")
            }

            onStateChanged = { _, newState ->
                connectionState = getStateText(newState)
            }

            onReconnecting = { attempt, delay ->
                reconnectInfo = "重连: 第 ${attempt} 次, 延迟 ${delay / 1000}s"
                appendLog("[重连] 第 ${attempt} 次重连，延迟 ${delay}ms")
            }

            onHeartbeat = { type ->
                heartbeatInfo = when (type) {
                    HeartbeatType.PING_SENT -> "心跳: Ping 已发送"
                    HeartbeatType.PONG_RECEIVED -> "心跳: Pong 已收到"
                    HeartbeatType.TIMEOUT -> "心跳: 超时!"
                }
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

            Scroller {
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
                    }

                    // === 操作按钮区域 ===
                    SectionView("操作") {
                        View {
                            attr {
                                flexDirectionRow()
                                flexWrapWrap()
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
                                    border(Border(1f, BorderStyle.SOLID, Color(0xFFDDDDDD)))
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
                                    ctx.wsManager.send(ctx.inputText)
                                    ctx.appendLog("[发送文本] ${ctx.inputText}")
                                }
                            }
                        }
                        View {
                            attr {
                                flexDirectionRow()
                                flexWrapWrap()
                                marginTop(8f)
                            }
                            ActionButton("发送二进制", 0xFF9C27B0) {
                                val testBytes = ctx.inputText.ifEmpty { "Hello Binary" }.encodeToByteArray()
                                ctx.wsManager.sendBinary(testBytes)
                                ctx.appendLog("[发送二进制] ${testBytes.size} 字节")
                            }
                            ActionButton("发送 Hex 测试", 0xFF607D8B) {
                                val hexBytes = byteArrayOf(0x00, 0x01, 0x02, 0xFF.toByte(), 0xFE.toByte(), 0x7F)
                                ctx.wsManager.sendBinary(hexBytes)
                                ctx.appendLog("[发送二进制] 固定 Hex: ${hexBytes.size} 字节")
                            }
                        }
                    }

                    // === 配置信息区域 ===
                    SectionView("当前配置") {
                        ConfigRow("URL", ctx.wsUrl)
                        ConfigRow("协议", "WSS (TLS/SSL 加密)")
                        ConfigRow("心跳间隔", "${ctx.wsManager.config.heartbeatOptions.intervalMs / 1000}s")
                        ConfigRow("最大丢失 Pong", "${ctx.wsManager.config.heartbeatOptions.maxMissedPongs} 次")
                        ConfigRow("重连策略", "指数退避 (2s → 4s → 8s → ... → 60s)")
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
                                    text(ctx.messageLog)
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

    private var logSeq = 0

    private fun appendLog(text: String) {
        logSeq++
        messageLog = "[#${logSeq}] $text\n$messageLog"
        if (messageLog.length > 5000) {
            messageLog = messageLog.substring(0, 5000)
        }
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

    override fun pageDidDisappear() {
        super.pageDidDisappear()
        wsManager.destroy()
    }
}

// ===== Demo UI 辅助组件 =====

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
                border(Border(1f, BorderStyle.SOLID, Color(0xFFEEEEEE)))
            }
            content()
        }
    }
}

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
                text(value())
                fontSize(13f)
                color(Color(0xFF333333))
            }
        }
    }
}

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
