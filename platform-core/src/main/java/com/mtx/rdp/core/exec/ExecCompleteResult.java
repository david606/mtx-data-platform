package com.mtx.rdp.core.exec;

/**
 * 完成事务的结果。未知提交不是成功，也不是失败终态。
 */
public sealed interface ExecCompleteResult
        permits ExecCompleteResult.Completed, ExecCompleteResult.CommitUnknown, ExecCompleteResult.DefiniteFailure {

    boolean connectionReusable();

    record Completed(boolean connectionReusable) implements ExecCompleteResult {
    }

    record CommitUnknown(String detail, boolean connectionReusable) implements ExecCompleteResult {

        public CommitUnknown {
            if (detail == null || detail.isBlank()) {
                throw new IllegalArgumentException("未知提交说明不能为空");
            }
            connectionReusable = false;
        }
    }

    record DefiniteFailure(String detail, boolean connectionReusable) implements ExecCompleteResult {

        public DefiniteFailure {
            if (detail == null || detail.isBlank()) {
                throw new IllegalArgumentException("失败说明不能为空");
            }
        }
    }
}
