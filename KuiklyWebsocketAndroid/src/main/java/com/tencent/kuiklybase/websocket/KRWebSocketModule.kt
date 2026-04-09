package com.tencent.kuiklybase.websocket

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.tencent.kuikly.core.render.android.export.KuiklyRenderBaseModule
import com.tencent.kuikly.core.render.android.export.KuiklyRenderCallback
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
 * 基于 OkHttp 实现，继承 KuiklyRenderBaseModule。
 * KMP 层通过 toNative 调用 call()，原生端通过 keepCallbackAlive 的 callback 回传事件。
 *
 * 注册方式：
 * ```kotlin
 * moduleExport(KRWebSocketModule.MODULE_NAME) { KRWebSocketModule() }
 * ```
 */
class KRWebSocketModule : KuiklyRenderBaseModule() {

    companion object {
        const val MODULE_NAME = "KRWebSocketModule"
        private const val TAG = "KRWebSocketModule"
    }

    private var webSocket: WebSocket? = null
    private var client: OkHttpClient? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val timers = ConcurrentHashMap<String, Runnable>()

    /** connect 时传入的常驻回调，用于回传所有 WebSocket 事件 */
    private var wsEventCallback: KuiklyRenderCallback? = null

    /** 各定时器对应的常驻回调 */
    private val timerCallbacks = ConcurrentHashMap<String, KuiklyRenderCallback>()

    /** 网络监听的常驻回调 */
    private var networkEventCallback: KuiklyRenderCallback? = null

    override fun call(method: String, params: String?, callback: KuiklyRenderCallback?): Any? {
        val json = if (!params.isNullOrEmpty()) JSONObject(params) else JSONObject()
        return when (method) {
            "connect" -> {
                wsEventCallback = callback
                val url = json.optString("url", "")
                val timeoutMs = json.optLong("timeoutMs", 10000L)
                val headersJson = json.optJSONObject("headers")
                val headers = mutableMapOf<String, String>()
                headersJson?.keys()?.forEach { key ->
                    headers[key] = headersJson.optString(key, "")
                }
                connect(url, headers, timeoutMs)
            }
            "disconnect" -> {
                disconnect(json.optInt("code", 1000), json.optString("reason", ""))
            }
            "send" -> {
                send(json.optString("data", ""))
            }
            "startTimer" -> {
                val timerId = json.optString("timerId", "")
                Log.d(TAG, "startTimer: timerId=$timerId, interval=${json.optLong("intervalMs", 0)}, repeating=${json.optBoolean("repeating", false)}")
                timerCallbacks[timerId] = callback ?: return null
                startTimer(timerId, json.optLong("intervalMs", 0), json.optBoolean("repeating", false))
            }
            "stopTimer" -> {
                val timerId = json.optString("timerId", "")
                timerCallbacks.remove(timerId)
                stopTimer(timerId)
            }
            "registerNetwork" -> {
                networkEventCallback = callback
                // TODO: 实现 ConnectivityManager 网络监听
            }
            "unregisterNetwork" -> {
                networkEventCallback = null
                // TODO: 取消网络监听
            }
            else -> {
                Log.w(TAG, "Unknown method: $method")
            }
        }
    }

    /**
     * 通过常驻 callback 回传事件到 KMP 层
     */
    private fun notifyEvent(callback: KuiklyRenderCallback?, type: String, data: String = "") {
        callback?.invoke(mapOf("type" to type, "data" to data))
    }

    // ===== WebSocket =====

    private fun connect(url: String, headers: Map<String, String>, timeoutMs: Long) {
        webSocket?.close(1000, "Reconnecting")
        webSocket = null

        client = OkHttpClient.Builder()
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .pingInterval(0, TimeUnit.MILLISECONDS)
            .build()

        val requestBuilder = Request.Builder().url(url)
        headers.forEach { (key, value) -> requestBuilder.addHeader(key, value) }

        webSocket = client?.newWebSocket(requestBuilder.build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.d(TAG, "Connected: ${response.code}")
                mainHandler.post { notifyEvent(wsEventCallback, "connected") }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                mainHandler.post { notifyEvent(wsEventCallback, "message", text) }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                Log.d(TAG, "Closed: $code $reason")
                mainHandler.post {
                    val json = JSONObject().apply {
                        put("code", code)
                        put("reason", reason)
                    }
                    notifyEvent(wsEventCallback, "disconnected", json.toString())
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.e(TAG, "Error: ${t.message}", t)
                mainHandler.post {
                    notifyEvent(wsEventCallback, "error", t.message ?: "Unknown error")
                }
            }
        })
    }

    private fun disconnect(code: Int, reason: String) {
        webSocket?.close(code, reason)
        webSocket = null
    }

    private fun send(data: String): Boolean {
        return webSocket?.send(data) ?: false
    }

    // ===== 定时器 =====

    private fun startTimer(timerId: String, intervalMs: Long, repeating: Boolean) {
        stopTimer(timerId)

        if (repeating) {
            val runnable = object : Runnable {
                override fun run() {
                    Log.d(TAG, "Timer fired: timerId=$timerId")
                    val timerData = JSONObject().put("timerId", timerId).toString()
                    notifyEvent(timerCallbacks[timerId], "timer", timerData)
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
                val timerData = JSONObject().put("timerId", timerId).toString()
                notifyEvent(timerCallbacks.remove(timerId), "timer", timerData)
            }
            timers[timerId] = runnable
            mainHandler.postDelayed(runnable, intervalMs)
        }
    }

    private fun stopTimer(timerId: String) {
        timers.remove(timerId)?.let { mainHandler.removeCallbacks(it) }
    }
}
