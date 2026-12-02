package com.mtx.rdp.writer.devonly.json;

/**
 * 任务提交结果。
 */
public sealed interface DevOnlyJsonSubmitResult
        permits DevOnlyJsonSubmitResult.Accepted,
        DevOnlyJsonSubmitResult.Rejected,
        DevOnlyJsonSubmitResult.DefiniteFailure,
        DevOnlyJsonSubmitResult.CommitUnknown {

    record Accepted(String taskId, boolean connectionReusable) implements DevOnlyJsonSubmitResult {
    }

    record Rejected(String reason, boolean connectionReusable) implements DevOnlyJsonSubmitResult {
    }

    record DefiniteFailure(String reason, boolean connectionReusable) implements DevOnlyJsonSubmitResult {
    }

    record CommitUnknown(String reason, boolean connectionReusable) implements DevOnlyJsonSubmitResult {
    }
}