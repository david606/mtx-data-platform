package com.mtx.rdp.worker.kafka;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mtx.rdp.core.consumption.ConsumptionDisposition;
import com.mtx.rdp.core.consumption.ConsumptionHandling;
import com.mtx.rdp.core.pipeline.ConnectorResult;
import com.mtx.rdp.core.pipeline.IngestedPayload;
import com.mtx.rdp.core.pipeline.PipelineOutcome;
import com.mtx.rdp.core.pipeline.QualityResult;
import com.mtx.rdp.core.pipeline.TransformResult;
import com.mtx.rdp.core.pipeline.TransformedPayload;
import com.mtx.rdp.core.pipeline.WriteResult;
import com.mtx.rdp.messaging.kafka.ByteMessagePoller;
import com.mtx.rdp.messaging.kafka.KafkaConsumerConfigurations;
import com.mtx.rdp.messaging.kafka.NonCommittingKafkaPoller;
import com.mtx.rdp.pipeline.SinglePassPipeline;
import com.mtx.rdp.worker.kafka.WorkerKafkaConsumptionConfiguration.ByteConsumerOpener;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.MockConsumer;
import org.apache.kafka.clients.consumer.OffsetResetStrategy;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class WorkerKafkaConsumptionTest {

    @Test
    void successfulPipelineDoesNotCommitOffset() {
        assertZeroCommits(PipelineOutcome.SUCCEEDED, ConsumptionDisposition.PIPELINE_SUCCEEDED, false);
    }

    @Test
    void rejectedPipelineDoesNotCommitOffset() {
        assertZeroCommits(PipelineOutcome.QUALITY_REJECTED, ConsumptionDisposition.PIPELINE_REJECTED, false);
    }

    @Test
    void failedPipelineDoesNotCommitOffset() {
        assertZeroCommits(PipelineOutcome.WRITER_FAILED, ConsumptionDisposition.PIPELINE_FAILED, false);
    }

    @Test
    void adapterFailureDoesNotCommitOffset() {
        assertZeroCommits(PipelineOutcome.SUCCEEDED, ConsumptionDisposition.ADAPTER_FAILED, true);
    }

    @Test
    void repeatedDeliveryKeepsConfiguredSourceAndCommitsNothing() {
        AtomicInteger commits = new AtomicInteger();
        List<String> sources = new ArrayList<>();
        byte[] value = "order=1".getBytes(StandardCharsets.UTF_8);
        try (NonCommittingKafkaPoller poller = new NonCommittingKafkaPoller(
                        consumer(value, commits, new AtomicInteger(), false, 2), "mtx.raw");
                WorkerKafkaConsumption consumption = consumption(poller, PipelineOutcome.SUCCEEDED, sources)) {
            List<ConsumptionHandling> handlings = consumption.pollOnce();
            assertEquals(2, handlings.size());
            assertEquals(ConsumptionDisposition.PIPELINE_SUCCEEDED, handlings.get(0).disposition());
            assertEquals(ConsumptionDisposition.PIPELINE_SUCCEEDED, handlings.get(1).disposition());
            assertNotEquals(handlings.get(0).executionId(), handlings.get(1).executionId());
            assertEquals(List.of("store-a", "store-a"), sources);
        }
        assertEquals(0, commits.get());
    }

    @Test
    void autoCommitStaysDisabled() {
        Properties properties = KafkaConsumerConfigurations.byteConsumer("127.0.0.1:9092", "mtx-rdp", 10, 1000);
        assertEquals("false", properties.getProperty("enable.auto.commit"));
    }

    @Test
    void closeReleasesThePollerOnceAndDoesNotSwallowFailure() {
        AtomicInteger closes = new AtomicInteger();
        ByteMessagePoller poller = new ByteMessagePoller() {
            @Override
            public List<com.mtx.rdp.messaging.kafka.PolledValue> poll(Duration timeout) {
                return List.of();
            }

            @Override
            public void close() {
                closes.incrementAndGet();
                throw new IllegalStateException("关闭失败");
            }
        };
        WorkerKafkaConsumption consumption = consumption(poller, PipelineOutcome.SUCCEEDED, new ArrayList<>());
        IllegalStateException failure = assertThrows(IllegalStateException.class, consumption::close);
        assertEquals("关闭失败", failure.getMessage());
        consumption.close();
        assertEquals(1, closes.get());
    }

    @Test
    void contextCloseEndsTheConsumer() {
        MockConsumer<byte[], byte[]> consumer = new MockConsumer<>(OffsetResetStrategy.EARLIEST);
        AtomicReference<Properties> seen = new AtomicReference<>();
        new ApplicationContextRunner()
                .withUserConfiguration(PropertiesOnly.class, WorkerKafkaConsumptionConfiguration.class)
                .withBean(ByteConsumerOpener.class, () -> clientProperties -> {
                    seen.set(clientProperties);
                    return consumer;
                })
                .withPropertyValues(
                        "mtx.rdp.kafka.consumer.enabled=true",
                        "mtx.rdp.kafka.consumer.bootstrap-servers=127.0.0.1:1",
                        "mtx.rdp.kafka.consumer.topic=mtx.raw",
                        "mtx.rdp.kafka.consumer.group-id=mtx-rdp-test",
                        "mtx.rdp.kafka.consumer.source-name=store-a")
                .run(context -> {
                    assertTrue(context.containsBean("workerKafkaConsumption"));
                    assertFalse(consumer.closed());
                    assertEquals("false", seen.get().getProperty("enable.auto.commit"));
                });
        assertTrue(consumer.closed());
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
        AtomicInteger opens = new AtomicInteger();
        new ApplicationContextRunner()
                .withUserConfiguration(PropertiesOnly.class, WorkerKafkaConsumptionConfiguration.class)
                .withBean(ByteConsumerOpener.class, () -> clientProperties -> {
                    opens.incrementAndGet();
                    return new MockConsumer<>(OffsetResetStrategy.EARLIEST);
                })
                .withPropertyValues("mtx.rdp.kafka.consumer.enabled=true")
                .run(context -> {
                    StringBuilder text = new StringBuilder();
                    Throwable failure = context.getStartupFailure();
                    while (failure != null) {
                        if (failure.getMessage() != null) {
                            text.append(failure.getMessage());
                        }
                        failure = failure.getCause();
                    }
                    assertTrue(text.toString().contains("Kafka 消费配置不完整"));
                });
        assertEquals(0, opens.get());
    }

    private static void assertZeroCommits(
            PipelineOutcome outcome, ConsumptionDisposition disposition, boolean pollFails) {
        AtomicInteger commits = new AtomicInteger();
        AtomicInteger closes = new AtomicInteger();
        byte[] value = "order=1".getBytes(StandardCharsets.UTF_8);
        try (NonCommittingKafkaPoller poller = new NonCommittingKafkaPoller(
                        consumer(value, commits, closes, pollFails, 1), "mtx.raw");
                WorkerKafkaConsumption consumption = consumption(poller, outcome, new ArrayList<>())) {
            ConsumptionHandling handling = consumption.pollOnce().get(0);
            assertEquals(disposition, handling.disposition());
        }
        assertEquals(0, commits.get());
        assertEquals(1, closes.get());
    }

    private static WorkerKafkaConsumption consumption(
            ByteMessagePoller poller, PipelineOutcome outcome, List<String> sources) {
        WorkerKafkaConsumptionProperties properties = new WorkerKafkaConsumptionProperties();
        properties.setPollTimeout(Duration.ofMillis(200));
        return new WorkerKafkaConsumption(poller, new PipelineMessageHandler(pipeline(outcome, sources), "store-a"),
                properties);
    }

    private static SinglePassPipeline pipeline(PipelineOutcome outcome, List<String> sources) {
        return new SinglePassPipeline(
                (context, input) -> {
                    sources.add(input.sourceName());
                    return ConnectorResult.accepted(new IngestedPayload(input.rawPayload(), input.sourceName()));
                },
                (context, ingested) -> TransformResult.accepted(
                        new TransformedPayload(ingested.rawPayload(), ingested.sourceName(), "order=1")),
                (context, transformed) -> outcome == PipelineOutcome.QUALITY_REJECTED
                        ? QualityResult.rejected("结构缺少字段")
                        : QualityResult.passed(transformed),
                (context, accepted) -> outcome == PipelineOutcome.WRITER_FAILED
                        ? WriteResult.failed("写入失败")
                        : WriteResult.accepted("memory"));
    }

    @SuppressWarnings("unchecked")
    private static Consumer<byte[], byte[]> consumer(
            byte[] value, AtomicInteger commits, AtomicInteger closes, boolean pollFails, int copies) {
        List<ConsumerRecord<byte[], byte[]>> records = new ArrayList<>();
        for (int index = 0; index < copies; index++) {
            records.add(new ConsumerRecord<>("mtx.raw", 0, index, new byte[] {9}, value.clone()));
        }
        ConsumerRecords<byte[], byte[]> batch = new ConsumerRecords<>(
                Map.of(new TopicPartition("mtx.raw", 0), records));
        return (Consumer<byte[], byte[]>) Proxy.newProxyInstance(
                Consumer.class.getClassLoader(),
                new Class<?>[] {Consumer.class},
                (proxy, method, args) -> {
                    if (method.getName().startsWith("commit")) {
                        commits.incrementAndGet();
                        return null;
                    }
                    if ("poll".equals(method.getName())) {
                        if (pollFails) {
                            throw new IllegalStateException("拉取失败");
                        }
                        return batch;
                    }
                    if ("close".equals(method.getName())) {
                        closes.incrementAndGet();
                        return null;
                    }
                    if ("subscribe".equals(method.getName())) {
                        return null;
                    }
                    if (method.getReturnType().equals(boolean.class)) {
                        return false;
                    }
                    if (method.getReturnType().equals(int.class)) {
                        return 0;
                    }
                    if (method.getReturnType().equals(long.class)) {
                        return 0L;
                    }
                    return null;
                });
    }

    @Configuration
    @EnableConfigurationProperties(WorkerKafkaConsumptionProperties.class)
    static class PropertiesOnly {
    }
}
