package com.mtx.rdp.core.pipeline;

/**
 * 报文副本。调用方随后修改原数组时，执行中的副本保持不变。
 */
final class PayloadBytes {

    private PayloadBytes() {
    }

    static byte[] copy(byte[] source) {
        return source == null ? null : source.clone();
    }
}
