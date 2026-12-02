package com.mtx.rdp.writer.devonly.json;

/**
 * 任务完成事务结果。
 */
public sealed interface DevOnlyJsonCompleteResult
        permits DevOnlyJsonCompleteResult.Completed,
        DevOnlyJsonCompleteResult.DefiniteFailure,
        DevOnlyJsonCompleteResult.CommitUnknown {

    record Completed(boolean connectionReusable) implements DevOnlyJsonCompleteResult {
    }

    record DefiniteFailure(String reason, boolean connectionReusable) implements DevOnlyJsonCompleteResult {
    }

    record CommitUnknown(String reason, boolean connectionReusable) implements DevOnlyJsonCompleteResult {
    }
}