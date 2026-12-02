package com.mtx.rdp.writer.devonly.json;

/**
 * 任务领取结果。
 */
public sealed interface DevOnlyJsonClaimResult
        permits DevOnlyJsonClaimResult.Claimed,
        DevOnlyJsonClaimResult.None,
        DevOnlyJsonClaimResult.DefiniteFailure,
        DevOnlyJsonClaimResult.CommitUnknown {

    record Claimed(String taskId, String workerId, boolean connectionReusable) implements DevOnlyJsonClaimResult {
    }

    record None(boolean connectionReusable) implements DevOnlyJsonClaimResult {
    }

    record DefiniteFailure(String reason, boolean connectionReusable) implements DevOnlyJsonClaimResult {
    }

    record CommitUnknown(String reason, boolean connectionReusable) implements DevOnlyJsonClaimResult {
    }
}