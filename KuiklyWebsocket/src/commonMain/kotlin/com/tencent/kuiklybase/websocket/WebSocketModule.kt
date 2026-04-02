package com.tencent.kuiklybase.websocket

import com.tencent.kuikly.core.module.Module
import com.tencent.kuikly.core.nvi.serialization.json.JSONObject

/**
 * KuiklyWebsocket Module —— Kuikly Pager 层集成入口
 *
 * 在 Pager 的 createExternalModules() 中注册此 Module，
 * 即可在页面中使用 WebSocket 通信能力。
 *
 * 使用方式：
 * ```kotlin
 * class MyPage : BasePager() {
 *     override fun createExternalModules(): Map<String, Module>? {
 *         return mapOf(
 *             WebSocketModule.MODULE_NAME to WebSocketModule()
 *         )
 *     }
 *
 *     override fun created() {
 *         super.created()
 *         val wsModule = acquireModule<WebSocketModule>(WebSocketModule.MODULE_NAME)
 *         wsModule.manager.configure("wss://example.com/ws") {
 *             heartbeat { intervalMs = 15000L }
 *             reconnect { enabled = true }
 *             onMessage = { msg -> handleMessage(msg) }
 *         }
 *         wsModule.manager.connect()
 *     }
 * }
 * ```
 *
 * 注意：原生端需要注册对应的 KRWebSocketModule，负责实现 WebSocketNativeBridge 接口。
 */
class WebSocketModule : Module() {

    /** WebSocket 核心管理器 */
    val manager = WebSocketManager()

    override fun moduleName(): String = MODULE_NAME

    /**
     * 接收原生端消息
     * 原生 Module 通过 callKotlin 将 WebSocket 事件回调到 KMP 层
     */
    fun onNativeCallback(type: String, data: String) {
        when (type) {
            CALLBACK_CONNECTED -> manager.onNativeConnected()
            CALLBACK_DISCONNECTED -> {
                val json = try { JSONObject(data) } catch (e: Exception) { JSONObject() }
                manager.onNativeDisconnected(
                    json.optInt("code", 0),
                    json.optString("reason", "")
                )
            }
            CALLBACK_MESSAGE -> manager.onNativeMessage(data)
            CALLBACK_ERROR -> manager.onNativeError(data)
        }
    }

    companion object {
        const val MODULE_NAME = "KRWebSocketModule"

        // 原生回调类型常量
        const val CALLBACK_CONNECTED = "connected"
        const val CALLBACK_DISCONNECTED = "disconnected"
        const val CALLBACK_MESSAGE = "message"
        const val CALLBACK_ERROR = "error"

        // 调用原生方法名常量
        const val METHOD_CONNECT = "connect"
        const val METHOD_DISCONNECT = "disconnect"
        const val METHOD_SEND = "send"
    }
}
