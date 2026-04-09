# @yuki8273/kuikly-websocket

适配 Kuikly 框架的鸿蒙端 WebSocket 连接管理组件，基于 HarmonyOS @ohos.net.webSocket 实现。

项目地址：[https://github.com/Kuikly-contrib/KuiklyWebsocket](https://github.com/Kuikly-contrib/KuiklyWebsocket)

## 功能特性

- **WebSocket 连接管理**：connect / disconnect / send
- **心跳保活**：KMP 层自动 Ping-Pong 检测，原生端提供定时器支持
- **断线自动重连**：指数退避策略（2s → 4s → 8s → ... → 60s）
- **网络状态监听**：Wi-Fi ↔ 蜂窝切换主动重连
- **生命周期感知**：后台断开省电，前台自动恢复
- **强制 WSS**：要求 wss:// 加密连接

## 安装

```bash
ohpm install @yuki8273/kuikly-websocket
```

## 引入方式

```typescript
import { KRWebSocketModule } from '@yuki8273/kuikly-websocket'
```

## 注册 Module

在 Adapter 中注册：

```typescript
registerExternalModule("KRWebSocketModule", () => new KRWebSocketModule())
```

## 权限配置

网络访问需要在 module.json5 中声明：

```json5
"requestPermissions": [
  { "name": "ohos.permission.INTERNET" }
]
```

## API

Module 通过 `call(method, params, callback)` 与 KMP 层通信：

| 方法 | 参数 | 说明 |
|------|------|------|
| `connect` | `{url, headers, timeoutMs}` | 建立 WebSocket 连接 |
| `disconnect` | `{code, reason}` | 断开连接 |
| `send` | `{data}` | 发送文本数据 |
| `startTimer` | `{timerId, intervalMs, repeating}` | 启动定时器 |
| `stopTimer` | `{timerId}` | 停止定时器 |
| `registerNetwork` | - | 注册网络状态监听 |
| `unregisterNetwork` | - | 注销网络状态监听 |

## 事件回调

通过 `connect` 方法的 callback 回传 WebSocket 事件：

| 事件类型 | data | 说明 |
|----------|------|------|
| `connected` | - | 连接成功 |
| `disconnected` | `{code, reason}` | 连接断开 |
| `message` | 消息内容 | 收到消息 |
| `error` | 错误信息 | 发生错误 |
| `timer` | `{timerId}` | 定时器触发 |
| `network` | `{isAvailable, networkType}` | 网络状态变化 |
