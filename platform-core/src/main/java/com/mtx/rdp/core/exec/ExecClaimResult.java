package com.mtx.rdp.core.exec;

import com.mtx.rdp.core.payload.RawPayloadRef;

/**
 * 一次领取的结果。只有明确提交成功才携带任务和尝试。
 */
public sealed interface ExecClaimResult
        permits ExecClaimResult.Claimed, ExecClaimResult.None,
        ExecClaimResult.CommitUnknown, ExecClaimResult.DefiniteFailure {

    boolean connectionReusable();

    record Claimed(
            RawPayloadRef taskId,
            RawPayloadRef attemptId,
            RawPayloadRef rawPayloadRef,
            String workerId,
            boolean connectionReusable) implements ExecClaimResult {

        public Claimed {
            if (taskId == null || attemptId == null || rawPayloadRef == null || workerId == null || workerId.isEmpty()) {
                throw new IllegalArgumentException("领取结果不完整");
            }
        }
    }

    record None(boolean connectionReusable) implements ExecClaimResult {
    }

    record CommitUnknown(String detail, boolean connectionReusable) implements ExecClaimResult {

        public CommitUnknown {
            if (detail == null || detail.isBlank()) {
                throw new IllegalArgumentException("未知提交说明不能为空");
            }
            connectionReusable = false;
        }
    }

    record DefiniteFailure(String detail, boolean connectionReusable) implements ExecClaimResult {

        public DefiniteFailure {
            if (detail == null || detail.isBlank()) {
                throw new IllegalArgumentException("失败说明不能为空");
            }
        }
    }
}
