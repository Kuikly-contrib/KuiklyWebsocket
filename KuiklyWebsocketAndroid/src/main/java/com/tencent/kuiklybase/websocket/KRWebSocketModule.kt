package com.tencent.kuiklybase.websocket

import android.os.Handler
import android.os.Looper
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Android 端 WebSocket 原生 Module
 *
 * 基于 OkHttp WebSocket 实现，提供底层 WebSocket 通信能力。
 * 通过 Kuikly Module 机制与 KMP 层的 WebSocketManager 交互。
 *
 * 使用方式（在 Android 宿主 Adapter 中注册）：
 * ```kotlin
 * override fun createExternalModule(moduleName: String): KuiklyRenderExternalModule? {
 *     return when (moduleName) {
 *         "KRWebSocketModule" -> KRWebSocketModule()
 *         else -> null
 *     }
 * }
 * ```
 *
 * 依赖：
 * - OkHttp 4.x+（`implementation("com.squareup.okhttp3:okhttp:4.12.0")`）
 */
class KRWebSocketModule {

    companion object {
        const val MODULE_NAME = "KRWebSocketModule"
        private const val TAG = "KRWebSocketModule"
    }

    private var webSocket: WebSocket? = null
    private var client: OkHttpClient? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val timers = ConcurrentHashMap<String, Runnable>()

    /** KMP 层回调接口（由框架注入） */
    var onCallback: ((type: String, data: String) -> Unit)? = null

    /**
     * 建立 WebSocket 连接
     */
    fun connect(url: String, headers: Map<String, String>, timeoutMs: Long) {
        // 关闭已有连接
        webSocket?.close(1000, "Reconnecting")
        webSocket = null

        client = OkHttpClient.Builder()
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS) // WebSocket 不设读超时
            .writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .pingInterval(0, TimeUnit.MILLISECONDS) // 由 KMP 层管理心跳
            .build()

        val requestBuilder = Request.Builder().url(url)
        headers.forEach { (key, value) ->
            requestBuilder.addHeader(key, value)
        }

        val request = requestBuilder.build()

        webSocket = client?.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.d(TAG, "WebSocket connected: ${response.code}")
                mainHandler.post {
                    onCallback?.invoke("connected", "")
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                mainHandler.post {
                    onCallback?.invoke("message", text)
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                Log.d(TAG, "WebSocket closing: $code $reason")
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                Log.d(TAG, "WebSocket closed: $code $reason")
                mainHandler.post {
                    val json = JSONObject().apply {
                        put("code", code)
                        put("reason", reason)
                    }
                    onCallback?.invoke("disconnected", json.toString())
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.e(TAG, "WebSocket error: ${t.message}", t)
                mainHandler.post {
                    onCallback?.invoke("error", t.message ?: "Unknown error")
                }
            }
        })
    }

    /**
     * 断开 WebSocket 连接
     */
    fun disconnect(code: Int, reason: String) {
        webSocket?.close(code, reason)
        webSocket = null
    }

    /**
     * 发送文本数据
     */
    fun send(data: String): Boolean {
        return webSocket?.send(data) ?: false
    }

    /**
     * 启动定时器
     */
    fun startTimer(timerId: String, intervalMs: Long, repeating: Boolean, callback: () -> Unit) {
        stopTimer(timerId) // 先清除已有定时器

        if (repeating) {
            val runnable = object : Runnable {
                override fun run() {
                    callback()
                    if (timers.containsKey(timerId)) {
                        mainHandler.postDelayed(this, intervalMs)
                    }
                }
            }
            timers[timerId] = runnable
            mainHandler.postDelayed(runnable, intervalMs)
        } else {
            val runnable = Runnable {
                timers.remove(timerId)
                callback()
            }
            timers[timerId] = runnable
            mainHandler.postDelayed(runnable, intervalMs)
        }
    }

    /**
     * 停止定时器
     */
    fun stopTimer(timerId: String) {
        timers.remove(timerId)?.let {
            mainHandler.removeCallbacks(it)
        }
    }

    /**
     * 销毁模块，释放所有资源
     */
    fun destroy() {
        // 停止所有定时器
        timers.forEach { (_, runnable) ->
            mainHandler.removeCallbacks(runnable)
        }
        timers.clear()

        // 关闭 WebSocket
        webSocket?.close(1000, "Module destroyed")
        webSocket = null

        // 关闭 OkHttpClient
        client?.dispatcher?.executorService?.shutdown()
        client = null
    }
}
