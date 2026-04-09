//
//  KRWebSocketModule.m
//  KuiklyWebsocket
//
//  基于 NSURLSessionWebSocketTask 实现（iOS 13+）
//  不依赖任何第三方库
//

#import "KRWebSocketModule.h"

@interface KRWebSocketModule () <NSURLSessionDelegate, NSURLSessionWebSocketDelegate>

@property (nonatomic, strong, nullable) NSURLSession *session;
@property (nonatomic, strong, nullable) NSURLSessionWebSocketTask *webSocketTask;
@property (nonatomic, strong) NSMutableDictionary<NSString *, dispatch_source_t> *timers;
@property (nonatomic, strong) dispatch_queue_t timerQueue;

@end

@implementation KRWebSocketModule

- (instancetype)init {
    self = [super init];
    if (self) {
        _timers = [NSMutableDictionary dictionary];
        _timerQueue = dispatch_queue_create("com.kuiklybase.websocket.timer", DISPATCH_QUEUE_SERIAL);
    }
    return self;
}

#pragma mark - WebSocket 连接

- (void)connectWithUrl:(NSString *)url
               headers:(NSDictionary<NSString *, NSString *> *)headers
             timeoutMs:(NSTimeInterval)timeoutMs {
    // 断开已有连接
    [self disconnectWithCode:1000 reason:@"Reconnecting"];

    NSURLSessionConfiguration *config = [NSURLSessionConfiguration defaultSessionConfiguration];
    config.timeoutIntervalForRequest = timeoutMs / 1000.0;
    config.timeoutIntervalForResource = timeoutMs / 1000.0;

    self.session = [NSURLSession sessionWithConfiguration:config
                                                delegate:self
                                           delegateQueue:[NSOperationQueue mainQueue]];

    NSURL *wsURL = [NSURL URLWithString:url];
    if (!wsURL) {
        [self notifyCallback:@"error" data:@"Invalid WebSocket URL"];
        return;
    }

    NSMutableURLRequest *request = [NSMutableURLRequest requestWithURL:wsURL];
    [headers enumerateKeysAndObjectsUsingBlock:^(NSString *key, NSString *value, BOOL *stop) {
        [request setValue:value forHTTPHeaderField:key];
    }];

    self.webSocketTask = [self.session webSocketTaskWithRequest:request];
    [self.webSocketTask resume];
    [self receiveMessage];
}

- (void)disconnectWithCode:(NSInteger)code reason:(NSString *)reason {
    [self.webSocketTask cancelWithCloseCode:code reason:[reason dataUsingEncoding:NSUTF8StringEncoding]];
    self.webSocketTask = nil;
    [self.session invalidateAndCancel];
    self.session = nil;
}

- (void)send:(NSString *)data {
    if (!self.webSocketTask) return;

    NSURLSessionWebSocketMessage *message = [[NSURLSessionWebSocketMessage alloc] initWithString:data];
    [self.webSocketTask sendMessage:message completionHandler:^(NSError * _Nullable error) {
        if (error) {
            dispatch_async(dispatch_get_main_queue(), ^{
                [self notifyCallback:@"error" data:error.localizedDescription ?: @"Send failed"];
            });
        }
    }];
}

- (void)sendBinary:(NSString *)base64Data {
    if (!self.webSocketTask) return;

    NSData *binaryData = [[NSData alloc] initWithBase64EncodedString:base64Data options:0];
    if (!binaryData) {
        [self notifyCallback:@"error" data:@"Invalid Base64 data"];
        return;
    }

    NSURLSessionWebSocketMessage *message = [[NSURLSessionWebSocketMessage alloc] initWithData:binaryData];
    [self.webSocketTask sendMessage:message completionHandler:^(NSError * _Nullable error) {
        if (error) {
            dispatch_async(dispatch_get_main_queue(), ^{
                [self notifyCallback:@"error" data:error.localizedDescription ?: @"Send binary failed"];
            });
        }
    }];
}

#pragma mark - 消息接收循环

- (void)receiveMessage {
    if (!self.webSocketTask) return;

    __weak typeof(self) weakSelf = self;
    [self.webSocketTask receiveMessageWithCompletionHandler:^(NSURLSessionWebSocketMessage * _Nullable message, NSError * _Nullable error) {
        __strong typeof(weakSelf) strongSelf = weakSelf;
        if (!strongSelf) return;

        if (error) {
            dispatch_async(dispatch_get_main_queue(), ^{
                // 区分正常关闭和异常
                if (error.code == 57 || error.code == NSURLErrorCancelled) {
                    NSDictionary *closeInfo = @{
                        @"code": @(1000),
                        @"reason": @"Connection closed"
                    };
                    NSData *jsonData = [NSJSONSerialization dataWithJSONObject:closeInfo options:0 error:nil];
                    NSString *jsonStr = [[NSString alloc] initWithData:jsonData encoding:NSUTF8StringEncoding];
                    [strongSelf notifyCallback:@"disconnected" data:jsonStr ?: @""];
                } else {
                    [strongSelf notifyCallback:@"error" data:error.localizedDescription ?: @"Receive failed"];
                }
            });
            return;
        }

        if (message) {
            switch (message.type) {
                case NSURLSessionWebSocketMessageTypeString: {
                    NSString *text = message.string;
                    if (text) {
                        dispatch_async(dispatch_get_main_queue(), ^{
                            [strongSelf notifyCallback:@"message" data:text];
                        });
                    }
                    break;
                }
                case NSURLSessionWebSocketMessageTypeData: {
                    NSData *data = message.data;
                    if (data) {
                        NSString *base64 = [data base64EncodedStringWithOptions:0];
                        dispatch_async(dispatch_get_main_queue(), ^{
                            [strongSelf notifyCallback:@"binaryMessage" data:base64];
                        });
                    }
                    break;
                }
            }
        }

        // 继续接收下一条消息
        [strongSelf receiveMessage];
    }];
}

#pragma mark - 定时器

- (void)startTimerWithId:(NSString *)timerId
              intervalMs:(NSTimeInterval)intervalMs
               repeating:(BOOL)repeating
                callback:(void (^)(void))callback {
    [self stopTimerWithId:timerId];

    dispatch_source_t timer = dispatch_source_create(DISPATCH_SOURCE_TYPE_TIMER, 0, 0, dispatch_get_main_queue());

    uint64_t interval = (uint64_t)(intervalMs * NSEC_PER_MSEC);
    uint64_t leeway = (uint64_t)(100 * NSEC_PER_MSEC); // 100ms 容差

    if (repeating) {
        dispatch_source_set_timer(timer, dispatch_time(DISPATCH_TIME_NOW, interval), interval, leeway);
    } else {
        dispatch_source_set_timer(timer, dispatch_time(DISPATCH_TIME_NOW, interval), DISPATCH_TIME_FOREVER, leeway);
    }

    __weak typeof(self) weakSelf = self;
    dispatch_source_set_event_handler(timer, ^{
        if (callback) {
            callback();
        }
        if (!repeating) {
            [weakSelf stopTimerWithId:timerId];
        }
    });

    dispatch_async(self.timerQueue, ^{
        self.timers[timerId] = timer;
    });
    dispatch_resume(timer);
}

- (void)stopTimerWithId:(NSString *)timerId {
    dispatch_sync(self.timerQueue, ^{
        dispatch_source_t timer = self.timers[timerId];
        if (timer) {
            dispatch_source_cancel(timer);
            [self.timers removeObjectForKey:timerId];
        }
    });
}

#pragma mark - NSURLSessionWebSocketDelegate

- (void)URLSession:(NSURLSession *)session webSocketTask:(NSURLSessionWebSocketTask *)webSocketTask didOpenWithProtocol:(NSString *)protocol {
    [self notifyCallback:@"connected" data:@""];
}

- (void)URLSession:(NSURLSession *)session webSocketTask:(NSURLSessionWebSocketTask *)webSocketTask didCloseWithCode:(NSURLSessionWebSocketCloseCode)closeCode reason:(NSData *)reason {
    NSString *reasonStr = reason ? [[NSString alloc] initWithData:reason encoding:NSUTF8StringEncoding] : @"";
    NSDictionary *closeInfo = @{
        @"code": @(closeCode),
        @"reason": reasonStr ?: @""
    };
    NSData *jsonData = [NSJSONSerialization dataWithJSONObject:closeInfo options:0 error:nil];
    NSString *jsonStr = [[NSString alloc] initWithData:jsonData encoding:NSUTF8StringEncoding];
    [self notifyCallback:@"disconnected" data:jsonStr ?: @""];
}

#pragma mark - 回调通知

- (void)notifyCallback:(NSString *)type data:(NSString *)data {
    if (self.onCallback) {
        self.onCallback(type, data);
    }
}

#pragma mark - 生命周期

- (void)destroy {
    // 停止所有定时器
    dispatch_sync(self.timerQueue, ^{
        [self.timers enumerateKeysAndObjectsUsingBlock:^(NSString *key, dispatch_source_t timer, BOOL *stop) {
            dispatch_source_cancel(timer);
        }];
        [self.timers removeAllObjects];
    });

    // 关闭 WebSocket
    [self disconnectWithCode:1000 reason:@"Module destroyed"];
}

- (void)dealloc {
    [self destroy];
}

@end
