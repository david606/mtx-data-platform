package com.mtx.rdp.core.ods;

/**
 * 把已保存原文的状态改成索引结果。
 * <pre>
 * 1. 只允许从调用方给出的当前状态改到下一个状态。
 * 2. 影响行数不是 1 是明确失败，不推断 Doris 是否已经写过。
 * 3. 提交失败是结果未知。未知之后不得换一个新摄取身份重放。
 * </pre>
 */
public sealed interface OdsStatusResult
        permits OdsStatusResult.Updated, OdsStatusResult.DefiniteFailure, OdsStatusResult.CommitUnknown {

    record Updated(OdsIngestionStatus status) implements OdsStatusResult {

        public Updated {
            if (status == null) {
                throw new IllegalArgumentException("摄取状态不能为空");
            }
        }
    }

    record DefiniteFailure(String detail) implements OdsStatusResult {

        public DefiniteFailure {
            if (detail == null || detail.isBlank()) {
                throw new IllegalArgumentException("失败说明不能为空");
            }
        }
    }

    record CommitUnknown(String detail) implements OdsStatusResult {

        public CommitUnknown {
            if (detail == null || detail.isBlank()) {
                throw new IllegalArgumentException("未知结果说明不能为空");
            }
        }
    }
}
