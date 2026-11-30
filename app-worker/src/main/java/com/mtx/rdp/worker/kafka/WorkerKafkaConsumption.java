package com.mtx.rdp.worker.kafka;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import com.mtx.rdp.core.consumption.ConsumptionHandling;
import com.mtx.rdp.messaging.kafka.ByteMessagePoller;
import com.mtx.rdp.messaging.kafka.PolledValue;

/**
 * 一次拉取后交给 Pipeline。
 * <pre>
 * 1. 不提交 Offset，也不在失败后重试。
 * 2. 关闭时只关闭底层拉取器一次，关闭异常原样抛出。
 * </pre>
 */
public final class WorkerKafkaConsumption implements AutoCloseable {

    private final ByteMessagePoller poller;

    private final PipelineMessageHandler handler;

    private final WorkerKafkaConsumptionProperties properties;

    private final AtomicBoolean closed = new AtomicBoolean();

    public WorkerKafkaConsumption(
            ByteMessagePoller poller,
            PipelineMessageHandler handler,
            WorkerKafkaConsumptionProperties properties) {
        if (poller == null || handler == null || properties == null) {
            throw new IllegalArgumentException("消费装配不能为空");
        }
        this.poller = poller;
        this.handler = handler;
        this.properties = properties;
    }

    public List<ConsumptionHandling> pollOnce() {
        List<PolledValue> values;
        try {
            values = poller.poll(properties.getPollTimeout());
        } catch (RuntimeException exception) {
            String detail = exception.getMessage();
            if (detail == null || detail.isBlank()) {
                detail = exception.getClass().getSimpleName();
            }
            return List.of(ConsumptionHandling.adapterFailed(detail));
        }
        List<ConsumptionHandling> handlings = new ArrayList<>();
        for (PolledValue value : values) {
            handlings.add(handler.handle(value.value()));
        }
        return List.copyOf(handlings);
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        poller.close();
    }
}
