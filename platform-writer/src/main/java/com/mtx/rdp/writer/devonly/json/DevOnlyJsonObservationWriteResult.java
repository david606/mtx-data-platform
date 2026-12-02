package com.mtx.rdp.writer.devonly.json;

/**
 * 执行事务内的观察登记结果。Inserted 尚未提交，要等任务完成语句一起提交。
 */
public sealed interface DevOnlyJsonObservationWriteResult
        permits DevOnlyJsonObservationWriteResult.Inserted,
                DevOnlyJsonObservationWriteResult.Existing,
                DevOnlyJsonObservationWriteResult.Conflict,
                DevOnlyJsonObservationWriteResult.DefiniteFailure {

    record Inserted() implements DevOnlyJsonObservationWriteResult {
    }

    record Existing() implements DevOnlyJsonObservationWriteResult {
    }

    record Conflict() implements DevOnlyJsonObservationWriteResult {
    }

    record DefiniteFailure(String reason, boolean connectionReusable) implements DevOnlyJsonObservationWriteResult {
    }
}
