package com.mtx.rdp.worker.kafka;

import java.util.ArrayList;
import java.util.List;

import com.mtx.rdp.core.consumption.ConsumptionHandling;
import com.mtx.rdp.messaging.kafka.ByteMessagePoller;
import com.mtx.rdp.messaging.kafka.PolledValue;

/**
 * 一次拉取后交给 Pipeline。
 * 不提交 Offset，也不在失败后重试。
 */
public final class WorkerKafkaConsumption {

    private final ByteMessagePoller poller;

    private final PipelineMessageHandler handler;

    private final WorkerKafkaConsumptionProperties properties;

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
}
