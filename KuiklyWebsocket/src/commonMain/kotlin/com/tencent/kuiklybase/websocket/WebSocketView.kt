package com.tencent.kuiklybase.websocket

import com.tencent.kuikly.core.base.*
import com.tencent.kuikly.core.views.View
import com.tencent.kuikly.core.views.Text

/**
 * WebSocket 连接状态监控组件
 *
 * 可选组件，用于在 Debug 模式下展示 WebSocket 连接状态和心跳信息。
 *
 * 使用方式：
 * ```kotlin
 * WebSocketStatusView(manager = wsManager) {
 *     showHeartbeat = true
 *     theme { primaryColor = 0xFF4F8FFF }
 * }
 * ```
 */
fun ViewContainer<*, *>.WebSocketStatusView(
    manager: WebSocketManager,
    config: WebSocketStatusConfig.() -> Unit = {}
) {
    val cfg = WebSocketStatusConfig().apply(config)
    val state = manager.state

    View {
        attr {
            width(cfg.width)
            padding(12f)
            backgroundColor(Color(cfg.themeOptions.backgroundColor))
            borderRadius(8f)
        }

        // 连接状态指示
        View {
            attr {
                flexDirectionRow()
                alignItemsCenter()
                marginBottom(8f)
            }

            // 状态圆点
            View {
                attr {
                    size(10f, 10f)
                    borderRadius(5f)
                    backgroundColor(Color(getStateColor(state)))
                    marginRight(8f)
                }
            }

            Text {
                attr {
                    text("WebSocket: ${getStateText(state)}")
                    fontSize(14f)
                    fontWeightBold()
                    color(Color(cfg.themeOptions.textColor))
                }
            }
        }

        // URL 显示
        if (cfg.showUrl && manager.config.url.isNotEmpty()) {
            Text {
                attr {
                    text("URL: ${manager.config.url}")
                    fontSize(11f)
                    color(Color(cfg.themeOptions.secondaryTextColor))
                    marginBottom(4f)
                }
            }
        }

        // 心跳信息
        if (cfg.showHeartbeat && manager.config.heartbeatOptions.enabled) {
            Text {
                attr {
                    text("心跳: ${manager.config.heartbeatOptions.intervalMs / 1000}s 间隔")
                    fontSize(11f)
                    color(Color(cfg.themeOptions.secondaryTextColor))
                    marginBottom(4f)
                }
            }
        }
    }
}

/**
 * WebSocket 状态监控组件配置
 */
class WebSocketStatusConfig {
    var width: Float = 300f
    var showUrl: Boolean = true
    var showHeartbeat: Boolean = true

    internal val themeOptions = StatusThemeOptions()

    fun theme(block: StatusThemeOptions.() -> Unit) {
        themeOptions.block()
    }
}

class StatusThemeOptions {
    var backgroundColor: Long = 0xFFF5F5F5
    var textColor: Long = 0xFF333333
    var secondaryTextColor: Long = 0xFF999999
}

private fun getStateColor(state: WebSocketState): Long {
    return when (state) {
        WebSocketState.CONNECTED -> 0xFF4CAF50
        WebSocketState.CONNECTING -> 0xFFFF9800
        WebSocketState.RECONNECTING -> 0xFFFF9800
        WebSocketState.DISCONNECTED -> 0xFFF44336
        WebSocketState.CLOSED -> 0xFF9E9E9E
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
