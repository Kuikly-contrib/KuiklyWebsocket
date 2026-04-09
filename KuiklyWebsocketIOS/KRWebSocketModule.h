//
//  KRWebSocketModule.h
//  KuiklyWebsocket
//
//  iOS 端 WebSocket 原生 Module
//  基于 NSURLSessionWebSocketTask 实现（iOS 13+）
//

#import <Foundation/Foundation.h>

NS_ASSUME_NONNULL_BEGIN

/**
 * KRWebSocketModule - iOS 端 WebSocket 原生 Module
 *
 * 使用方式（在 iOS 宿主 Adapter 中注册）：
 * ```objc
 * - (id<KuiklyRenderExternalModule>)createExternalModuleWithName:(NSString *)moduleName {
 *     if ([moduleName isEqualToString:@"KRWebSocketModule"]) {
 *         return [[KRWebSocketModule alloc] init];
 *     }
 *     return nil;
 * }
 * ```
 */
@interface KRWebSocketModule : NSObject

/// KMP 层回调 Block
/// @param type 回调类型: "connected", "disconnected", "message", "error"
/// @param data 回调数据
@property (nonatomic, copy, nullable) void (^onCallback)(NSString *type, NSString *data);

/// 建立 WebSocket 连接
/// @param url WebSocket 地址（wss://）
/// @param headers 自定义请求头
/// @param timeoutMs 连接超时时间（毫秒）
- (void)connectWithUrl:(NSString *)url
               headers:(NSDictionary<NSString *, NSString *> *)headers
             timeoutMs:(NSTimeInterval)timeoutMs;

/// 断开 WebSocket 连接
/// @param code 关闭状态码
/// @param reason 关闭原因
- (void)disconnectWithCode:(NSInteger)code reason:(NSString *)reason;

/// 发送文本数据
/// @param data 要发送的字符串数据
- (void)send:(NSString *)data;

/// 发送二进制数据
/// @param base64Data Base64 编码的二进制数据（原生端解码后以 Binary Frame 发送）
- (void)sendBinary:(NSString *)base64Data;

/// 启动定时器
/// @param timerId 定时器唯一标识
/// @param intervalMs 间隔时间（毫秒）
/// @param repeating 是否重复执行
/// @param callback 回调函数
- (void)startTimerWithId:(NSString *)timerId
              intervalMs:(NSTimeInterval)intervalMs
               repeating:(BOOL)repeating
                callback:(void (^)(void))callback;

/// 停止定时器
/// @param timerId 定时器唯一标识
- (void)stopTimerWithId:(NSString *)timerId;

/// 销毁模块
- (void)destroy;

@end

NS_ASSUME_NONNULL_END
