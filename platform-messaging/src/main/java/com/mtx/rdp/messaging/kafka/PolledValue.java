package com.mtx.rdp.messaging.kafka;

/**
 * 一次拉取得到的原始 Value。只复制字节，不保存业务身份。
 */
public record PolledValue(byte[] value) {

    public PolledValue {
        value = value == null ? null : value.clone();
    }

    @Override
    public byte[] value() {
        return value == null ? null : value.clone();
    }
}
