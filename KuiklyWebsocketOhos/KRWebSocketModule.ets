/**
 * KRWebSocketModule - 鸿蒙端 WebSocket 原生 Module
 *
 * 基于 @ohos.net.webSocket 实现
 *
 * 使用方式（在鸿蒙宿主 Adapter 中注册）：
 * ```ets
 * createExternalModule(moduleName: string): KuiklyRenderExternalModule | null {
 *     if (moduleName === 'KRWebSocketModule') {
 *         return new KRWebSocketModule()
 *     }
 *     return null
 * }
 * ```
 */
import webSocket from '@ohos.net.webSocket'

export class KRWebSocketModule {
    static readonly MODULE_NAME = 'KRWebSocketModule'

    private ws: webSocket.WebSocket | null = null
    private timers: Map<string, number> = new Map()

    /**
     * KMP 层回调
     */
    onCallback: ((type: string, data: string) => void) | null = null

    /**
     * 建立 WebSocket 连接
     */
    connect(url: string, headers: Record<string, string>, timeoutMs: number): void {
        // 关闭已有连接
        this.disconnect(1000, 'Reconnecting')

        this.ws = webSocket.createWebSocket()

        // 注册事件监听
        this.ws.on('open', (err, value) => {
            if (!err) {
                this.notifyCallback('connected', '')
            } else {
                this.notifyCallback('error', err.message || 'Connection failed')
            }
        })

        this.ws.on('message', (err, value) => {
            if (!err && typeof value === 'string') {
                this.notifyCallback('message', value)
            }
        })

        this.ws.on('close', (err, value) => {
            const closeInfo = JSON.stringify({
                code: value?.code || 0,
                reason: value?.reason || ''
            })
            this.notifyCallback('disconnected', closeInfo)
        })

        this.ws.on('error', (err) => {
            this.notifyCallback('error', err?.message || 'WebSocket error')
        })

        // 发起连接
        this.ws.connect(url, {
            header: headers
        }).catch((err: Error) => {
            this.notifyCallback('error', err.message || 'Connect failed')
        })
    }

    /**
     * 断开 WebSocket 连接
     */
    disconnect(code: number, reason: string): void {
        if (this.ws) {
            try {
                this.ws.close({
                    code: code,
                    reason: reason
                })
            } catch (e) {
                // 忽略关闭异常
            }
            this.ws = null
        }
    }

    /**
     * 发送文本数据
     */
    send(data: string): void {
        if (this.ws) {
            this.ws.send(data).catch((err: Error) => {
                this.notifyCallback('error', err.message || 'Send failed')
            })
        }
    }

    /**
     * 启动定时器
     */
    startTimer(timerId: string, intervalMs: number, repeating: boolean, callback: () => void): void {
        this.stopTimer(timerId)

        if (repeating) {
            const id = setInterval(() => {
                callback()
            }, intervalMs)
            this.timers.set(timerId, id)
        } else {
            const id = setTimeout(() => {
                this.timers.delete(timerId)
                callback()
            }, intervalMs)
            this.timers.set(timerId, id)
        }
    }

    /**
     * 停止定时器
     */
    stopTimer(timerId: string): void {
        const id = this.timers.get(timerId)
        if (id !== undefined) {
            clearTimeout(id)
            clearInterval(id)
            this.timers.delete(timerId)
        }
    }

    /**
     * 回调通知
     */
    private notifyCallback(type: string, data: string): void {
        if (this.onCallback) {
            this.onCallback(type, data)
        }
    }

    /**
     * 销毁模块
     */
    destroy(): void {
        // 停止所有定时器
        this.timers.forEach((id) => {
            clearTimeout(id)
            clearInterval(id)
        })
        this.timers.clear()

        // 关闭 WebSocket
        this.disconnect(1000, 'Module destroyed')
    }
}
