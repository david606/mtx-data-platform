package com.mtx.rdp.core.payload;

import java.util.Arrays;

/**
 * 按引用读取原文的结果。找到的正文对外只给出副本。
 */
public sealed interface RawPayloadReadResult
        permits RawPayloadReadResult.Found, RawPayloadReadResult.Missing, RawPayloadReadResult.Failed {

    static RawPayloadReadResult found(byte[] payload) {
        return new Found(payload);
    }

    static RawPayloadReadResult missing() {
        return new Missing();
    }

    static RawPayloadReadResult failed(String detail) {
        return new Failed(detail);
    }

    record Found(byte[] payload) implements RawPayloadReadResult {

        public Found {
            if (payload == null) {
                throw new IllegalArgumentException("读回正文不能是 null");
            }
            payload = payload.clone();
        }

        @Override
        public byte[] payload() {
            return payload.clone();
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Found found && Arrays.equals(payload, found.payload);
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(payload);
        }

        @Override
        public String toString() {
            return "Found[length=" + payload.length + "]";
        }
    }

    record Missing() implements RawPayloadReadResult {
    }

    record Failed(String detail) implements RawPayloadReadResult {

        public Failed {
            if (detail == null || detail.isBlank()) {
                throw new IllegalArgumentException("读取失败说明不能为空");
            }
        }
    }
}
