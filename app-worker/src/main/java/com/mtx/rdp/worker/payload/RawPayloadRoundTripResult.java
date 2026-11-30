package com.mtx.rdp.worker.payload;

import com.mtx.rdp.core.payload.RawPayloadRef;

/**
 * 串行读回核验的结果。成功只表示这一次保存后的正文与输入逐字节一致。
 */
public sealed interface RawPayloadRoundTripResult
        permits RawPayloadRoundTripResult.Matched,
        RawPayloadRoundTripResult.RejectedBeforeSave,
        RawPayloadRoundTripResult.SaveFailed,
        RawPayloadRoundTripResult.CommitUnknown,
        RawPayloadRoundTripResult.ReadFailed,
        RawPayloadRoundTripResult.Mismatch,
        RawPayloadRoundTripResult.ConnectionDiscarded {

    static RawPayloadRoundTripResult matched(RawPayloadRef reference) {
        return new Matched(reference);
    }

    static RawPayloadRoundTripResult rejectedBeforeSave(String detail) {
        return new RejectedBeforeSave(detail);
    }

    static RawPayloadRoundTripResult saveFailed(String detail) {
        return saveFailed(detail, true);
    }

    static RawPayloadRoundTripResult saveFailed(String detail, boolean connectionReusable) {
        return new SaveFailed(detail, connectionReusable);
    }

    static RawPayloadRoundTripResult commitUnknown(String detail) {
        return new CommitUnknown(detail);
    }

    static RawPayloadRoundTripResult readFailed(String detail) {
        return new ReadFailed(detail);
    }

    static RawPayloadRoundTripResult mismatch(String detail) {
        return new Mismatch(detail);
    }

    static RawPayloadRoundTripResult connectionDiscarded(RawPayloadRef reference) {
        return new ConnectionDiscarded(reference);
    }

    record Matched(RawPayloadRef reference) implements RawPayloadRoundTripResult {

        public Matched {
            if (reference == null) {
                throw new IllegalArgumentException("核验成功必须带引用");
            }
        }
    }

    record RejectedBeforeSave(String detail) implements RawPayloadRoundTripResult {

        public RejectedBeforeSave {
            requireDetail(detail);
        }
    }

    record SaveFailed(String detail, boolean connectionReusable) implements RawPayloadRoundTripResult {

        public SaveFailed {
            requireDetail(detail);
        }
    }

    record CommitUnknown(String detail) implements RawPayloadRoundTripResult {

        public CommitUnknown {
            requireDetail(detail);
        }
    }

    record ReadFailed(String detail) implements RawPayloadRoundTripResult {

        public ReadFailed {
            requireDetail(detail);
        }
    }

    record Mismatch(String detail) implements RawPayloadRoundTripResult {

        public Mismatch {
            requireDetail(detail);
        }
    }

    /**
     * 保存已经明确成功，但连接不可继续复用，因此没有读回。
     */
    record ConnectionDiscarded(RawPayloadRef reference) implements RawPayloadRoundTripResult {

        public ConnectionDiscarded {
            if (reference == null) {
                throw new IllegalArgumentException("连接不可复用时仍须保留已提交引用");
            }
        }
    }

    private static void requireDetail(String detail) {
        if (detail == null || detail.isBlank()) {
            throw new IllegalArgumentException("核验说明不能为空");
        }
    }
}
