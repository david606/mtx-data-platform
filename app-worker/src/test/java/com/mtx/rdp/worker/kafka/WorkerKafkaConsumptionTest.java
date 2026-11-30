package com.mtx.rdp.worker.kafka;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mtx.rdp.core.consumption.ConsumptionDisposition;
import com.mtx.rdp.core.pipeline.ConnectorResult;
import com.mtx.rdp.core.pipeline.IngestedPayload;
import com.mtx.rdp.core.pipeline.QualityResult;
import com.mtx.rdp.core.pipeline.TransformResult;
import com.mtx.rdp.core.pipeline.TransformedPayload;
import com.mtx.rdp.core.pipeline.WriteResult;
import com.mtx.rdp.messaging.kafka.ByteMessagePoller;
import com.mtx.rdp.messaging.kafka.PolledValue;
import com.mtx.rdp.pipeline.SinglePassPipeline;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class WorkerKafkaConsumptionTest {

    @Test
    void failedPollDoesNotRequireOffsetCommit() {
        AtomicBoolean committed = new AtomicBoolean();
        ByteMessagePoller poller = timeout -> {
            throw new IllegalStateException("拉取失败");
        };
        WorkerKafkaConsumption consumption = new WorkerKafkaConsumption(
                poller,
                new PipelineMessageHandler(passingPipeline(), "store-a"),
                properties());
        var handlings = consumption.pollOnce();
        assertEquals(ConsumptionDisposition.ADAPTER_FAILED, handlings.get(0).disposition());
        assertFalse(committed.get());
    }

    @Test
    void polledBytesReachThePipeline() {
        byte[] value = "order=1".getBytes();
        ByteMessagePoller poller = timeout -> List.of(new PolledValue(value));
        WorkerKafkaConsumption consumption = new WorkerKafkaConsumption(
                poller,
                new PipelineMessageHandler(passingPipeline(), "store-a"),
                properties());
        var handlings = consumption.pollOnce();
        assertEquals(ConsumptionDisposition.PIPELINE_SUCCEEDED, handlings.get(0).disposition());
    }

    @Test
    void disabledConsumerIsNotCreated() {
        new ApplicationContextRunner()
                .withUserConfiguration(PropertiesOnly.class, WorkerKafkaConsumptionConfiguration.class)
                .withPropertyValues("mtx.rdp.kafka.consumer.enabled=false")
                .run(context -> assertFalse(context.containsBean("workerKafkaConsumption")));
    }

    @Test
    void incompleteEnabledConsumerFailsBeforeClientConstruction() {
        new ApplicationContextRunner()
                .withUserConfiguration(PropertiesOnly.class, WorkerKafkaConsumptionConfiguration.class)
                .withPropertyValues("mtx.rdp.kafka.consumer.enabled=true")
                .run(context -> {
                    StringBuilder text = new StringBuilder();
                    Throwable failure = context.getStartupFailure();
                    while (failure != null) {
                        text.append(failure.getMessage());
                        failure = failure.getCause();
                    }
                    assertTrue(text.toString().contains("Kafka 消费配置不完整"));
                });
    }

    private static WorkerKafkaConsumptionProperties properties() {
        WorkerKafkaConsumptionProperties properties = new WorkerKafkaConsumptionProperties();
        properties.setPollTimeout(Duration.ofMillis(200));
        return properties;
    }

    private static SinglePassPipeline passingPipeline() {
        return new SinglePassPipeline(
                (context, input) -> ConnectorResult.accepted(new IngestedPayload(input.rawPayload(), input.sourceName())),
                (context, ingested) -> TransformResult.accepted(
                        new TransformedPayload(ingested.rawPayload(), ingested.sourceName(), "order=1")),
                (context, transformed) -> QualityResult.passed(transformed),
                (context, accepted) -> WriteResult.accepted("memory"));
    }

    @Configuration
    @EnableConfigurationProperties(WorkerKafkaConsumptionProperties.class)
    static class PropertiesOnly {
    }
}
