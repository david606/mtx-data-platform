package com.mtx.rdp.writer.devonly.json;

/**
 * 执行事务内的标准化登记结果。Rejected 不回滚已经写入的观察。
 */
public sealed interface DevOnlyJsonNormalizationWriteResult
        permits DevOnlyJsonNormalizationWriteResult.Inserted,
                DevOnlyJsonNormalizationWriteResult.Existing,
                DevOnlyJsonNormalizationWriteResult.Conflict,
                DevOnlyJsonNormalizationWriteResult.Rejected,
                DevOnlyJsonNormalizationWriteResult.DefiniteFailure {

    record Inserted() implements DevOnlyJsonNormalizationWriteResult {
    }

    record Existing() implements DevOnlyJsonNormalizationWriteResult {
    }

    record Conflict() implements DevOnlyJsonNormalizationWriteResult {
    }

    record Rejected(String reason) implements DevOnlyJsonNormalizationWriteResult {
    }

    record DefiniteFailure(String reason, boolean connectionReusable) implements DevOnlyJsonNormalizationWriteResult {
    }
}
