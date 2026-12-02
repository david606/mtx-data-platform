package com.mtx.rdp.writer.devonly.json;

/**
 * 执行前锁定 RUNNING 任务的结果。
 */
public sealed interface DevOnlyJsonLockResult
        permits DevOnlyJsonLockResult.Locked,
        DevOnlyJsonLockResult.DefiniteFailure,
        DevOnlyJsonLockResult.CommitUnknown {

    record Locked(String taskId, String workerId, DevOnlyJsonTaskLoaded task, boolean connectionReusable)
            implements DevOnlyJsonLockResult {
    }

    record DefiniteFailure(String reason, boolean connectionReusable) implements DevOnlyJsonLockResult {
    }

    record CommitUnknown(String reason, boolean connectionReusable) implements DevOnlyJsonLockResult {
    }
}