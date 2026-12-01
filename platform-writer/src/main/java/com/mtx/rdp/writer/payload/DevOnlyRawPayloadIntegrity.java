package com.mtx.rdp.writer.payload;

import java.util.Arrays;
import java.util.Objects;

/**
 * DEV_ONLY 探针表同一次读取的原文完整性结果。
 * <pre>
 * 1. 本类型不属于通用原文契约，不进入 RawPayloadReadResult。
 * 2. 行不存在与正文无法读取分开表示。空数组是合法正文，不是行不存在。
 * 3. payloadLength 或 payloadSha256 为 null 表示该列是 SQL NULL，不是空正文。
 * 4. 对外字节只给副本。文本不包含正文或摘要内容。
 * </pre>
 */
public sealed interface DevOnlyRawPayloadIntegrity
        permits DevOnlyRawPayloadIntegrity.Present, DevOnlyRawPayloadIntegrity.Absent,
        DevOnlyRawPayloadIntegrity.Unreadable {

    static DevOnlyRawPayloadIntegrity present(byte[] payload, Long payloadLength, byte[] payloadSha256) {
        return new Present(payload, payloadLength, payloadSha256);
    }

    static DevOnlyRawPayloadIntegrity absent() {
        return new Absent();
    }

    static DevOnlyRawPayloadIntegrity unreadable(String detail) {
        return new Unreadable(detail);
    }

    record Present(byte[] payload, Long payloadLength, byte[] payloadSha256) implements DevOnlyRawPayloadIntegrity {

        public Present {
            if (payload == null) {
                throw new IllegalArgumentException("读回正文不能是 null");
            }
            payload = payload.clone();
            payloadSha256 = payloadSha256 == null ? null : payloadSha256.clone();
        }

        @Override
        public byte[] payload() {
            return payload.clone();
        }

        @Override
        public byte[] payloadSha256() {
            return payloadSha256 == null ? null : payloadSha256.clone();
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Present present
                    && Arrays.equals(payload, present.payload)
                    && Objects.equals(payloadLength, present.payloadLength)
                    && Arrays.equals(payloadSha256, present.payloadSha256);
        }

        @Override
        public int hashCode() {
            return Objects.hash(Arrays.hashCode(payload), payloadLength, Arrays.hashCode(payloadSha256));
        }

        @Override
        public String toString() {
            return "Present[payloadLength=" + payload.length
                    + ", storedLengthPresent=" + (payloadLength != null)
                    + ", storedSha256Present=" + (payloadSha256 != null) + "]";
        }
    }

    record Absent() implements DevOnlyRawPayloadIntegrity {
    }

    record Unreadable(String detail) implements DevOnlyRawPayloadIntegrity {

        public Unreadable {
            if (detail == null || detail.isBlank()) {
                throw new IllegalArgumentException("读取失败说明不能为空");
            }
        }
    }
}
