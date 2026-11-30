package com.mtx.rdp.writer.memory;

import java.util.ArrayList;
import java.util.List;

import com.mtx.rdp.core.pipeline.PipelineExecutionContext;
import com.mtx.rdp.core.pipeline.TransformedPayload;
import com.mtx.rdp.core.pipeline.WriteResult;
import com.mtx.rdp.core.pipeline.WriterStage;

/**
 * 内存写入。
 * <pre>
 * 1. 为质量通过的数据保存一份字节副本和文本。
 * 2. 回执只标识这次内存写入，不是数据库记录。
 * 3. 不调用 Doris，也不连接开发或生产集群。
 * </pre>
 */
public final class InMemoryRecordWriter implements WriterStage {

    private final List<StoredRecord> stored = new ArrayList<>();

    @Override
    public WriteResult write(PipelineExecutionContext context, TransformedPayload accepted) {
        if (context == null || accepted == null) {
            return WriteResult.failed("写入输入不完整");
        }
        StoredRecord record = new StoredRecord(
                context.executionId(), accepted.rawPayload(), accepted.sourceName(), accepted.structuredText());
        synchronized (stored) {
            stored.add(record);
        }
        return WriteResult.accepted("memory:" + context.executionId());
    }

    public List<StoredRecord> stored() {
        synchronized (stored) {
            return List.copyOf(stored);
        }
    }

    /**
     * 一次内存写入留下的副本。字节数组对外只读出副本。
     */
    public record StoredRecord(String executionId, byte[] rawPayload, String sourceName, String structuredText) {

        public StoredRecord {
            rawPayload = rawPayload.clone();
        }

        @Override
        public byte[] rawPayload() {
            return rawPayload.clone();
        }
    }
}
