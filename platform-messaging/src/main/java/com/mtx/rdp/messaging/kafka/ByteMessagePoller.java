package com.mtx.rdp.messaging.kafka;

import java.time.Duration;
import java.util.List;

/**
 * 拉取原始消息字节。实现不得在拉取时提交 Offset。
 */
public interface ByteMessagePoller {

    List<PolledValue> poll(Duration timeout);
}
