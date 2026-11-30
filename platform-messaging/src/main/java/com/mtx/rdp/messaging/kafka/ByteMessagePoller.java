package com.mtx.rdp.messaging.kafka;

import java.time.Duration;
import java.util.List;

/**
 * 拉取原始消息字节。
 * 实现不得在拉取时提交 Offset。关闭只释放本实现持有的资源。
 */
public interface ByteMessagePoller extends AutoCloseable {

    List<PolledValue> poll(Duration timeout);

    @Override
    default void close() {
    }
}
