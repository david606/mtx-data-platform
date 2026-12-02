package com.mtx.rdp.writer.devonly.json;

/**
 * 基础设施失败后的独立记失败事务结果。第二段失败时不伪造终态。
 */
public sealed interface DevOnlyJsonFailResult
        permits DevOnlyJsonFailResult.Recorded,
        DevOnlyJsonFailResult.Unchanged,
        DevOnlyJsonFailResult.DefiniteFailure,
        DevOnlyJsonFailResult.CommitUnknown {

    record Recorded(boolean connectionReusable) implements DevOnlyJsonFailResult {
    }

    record Unchanged(String reason, boolean connectionReusable) implements DevOnlyJsonFailResult {
    }

    record DefiniteFailure(String reason, boolean connectionReusable) implements DevOnlyJsonFailResult {
    }

    record CommitUnknown(String reason, boolean connectionReusable) implements DevOnlyJsonFailResult {
    }
}