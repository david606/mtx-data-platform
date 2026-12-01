package com.mtx.rdp.worker.ods;

import com.mtx.rdp.messaging.kafka.ByteMessagePoller;
import com.mtx.rdp.messaging.kafka.PolledValue;
import com.mtx.rdp.writer.ods.OdsIngestion;
import com.mtx.rdp.writer.ods.OdsIngestionResult;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 一次不提交 Offset 的 ODS 拉取。
 * <pre>
 * 1. 不启动后台循环。调用方显式 pollOnce。
 * 2. 不调用 commitSync 或 commitAsync。
 * 3. 关闭时只关闭拉取器，不关闭 MySQL 或 Doris。
 * </pre>
 */
public final class OdsKafkaIngestion implements AutoCloseable {

    private final ByteMessagePoller poller;

    private final OdsIngestion ingestion;

    private final Duration pollTimeout;

    private final AtomicBoolean closed = new AtomicBoolean();

    public OdsKafkaIngestion(ByteMessagePoller poller, OdsIngestion ingestion, Duration pollTimeout) {
        if (poller == null || ingestion == null || pollTimeout == null
                || pollTimeout.isZero() || pollTimeout.isNegative()) {
            throw new IllegalArgumentException("ODS 拉取依赖不能为空");
        }
        this.poller = poller;
        this.ingestion = ingestion;
        this.pollTimeout = pollTimeout;
    }

    public List<OdsIngestionResult> pollOnce() {
        List<PolledValue> values = poller.poll(pollTimeout);
        List<OdsIngestionResult> results = new ArrayList<>();
        for (PolledValue value : values) {
            results.add(accept(value.value()));
        }
        return List.copyOf(results);
    }

    public OdsIngestion ingestion() {
        return ingestion;
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        poller.close();
    }

    private OdsIngestionResult accept(byte[] value) {
        try {
            return ingestion.accept(OdsKafkaMessage.parse(value));
        } catch (RuntimeException exception) {
            String detail = exception.getMessage();
            if (detail == null || detail.isBlank()) {
                detail = exception.getClass().getSimpleName();
            }
            return OdsIngestionResult.rejected(detail);
        }
    }
}
