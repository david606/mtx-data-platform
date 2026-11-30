package com.mtx.rdp.core.payload;

/**
 * 一次原文保存的结果。三类结果不能互相代替。
 * <pre>
 * 1. 明确成功才带引用。
 * 2. 明确失败表示没有留下这一笔保存，或者写操作失败后回滚已经完成。
 * 3. 提交结果未知不是明确失败。不得据此自动重试，也不得用一次查无记录推断已经回滚。
 * </pre>
 */
public sealed interface RawPayloadSaveResult
        permits RawPayloadSaveResult.Accepted,
                RawPayloadSaveResult.DefiniteFailure,
                RawPayloadSaveResult.CommitUnknown {

    static RawPayloadSaveResult accepted(RawPayloadRef reference) {
        return new Accepted(reference);
    }

    static RawPayloadSaveResult definiteFailure(String detail) {
        return new DefiniteFailure(detail);
    }

    static RawPayloadSaveResult commitUnknown(String detail) {
        return new CommitUnknown(detail);
    }

    record Accepted(RawPayloadRef reference) implements RawPayloadSaveResult {

        public Accepted {
            if (reference == null) {
                throw new IllegalArgumentException("成功保存必须带引用");
            }
        }
    }

    record DefiniteFailure(String detail) implements RawPayloadSaveResult {

        public DefiniteFailure {
            if (detail == null || detail.isBlank()) {
                throw new IllegalArgumentException("明确失败说明不能为空");
            }
        }
    }

    record CommitUnknown(String detail) implements RawPayloadSaveResult {

        public CommitUnknown {
            if (detail == null || detail.isBlank()) {
                throw new IllegalArgumentException("提交结果未知说明不能为空");
            }
        }
    }
}
