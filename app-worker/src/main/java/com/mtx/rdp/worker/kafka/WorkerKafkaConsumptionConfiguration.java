package com.mtx.rdp.worker.kafka;

import java.util.Properties;

import com.mtx.rdp.connector.memory.InMemoryMessageConnector;
import com.mtx.rdp.core.pipeline.WriterStage;
import com.mtx.rdp.messaging.kafka.KafkaConsumerConfigurations;
import com.mtx.rdp.messaging.kafka.NonCommittingKafkaPoller;
import com.mtx.rdp.pipeline.SinglePassPipeline;
import com.mtx.rdp.quality.structure.RequiredStructureCheck;
import com.mtx.rdp.transform.structure.Utf8StructureTransform;
import com.mtx.rdp.worker.doris.DorisWriterConfiguration;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * Worker 上的 Kafka 与 Pipeline 装配。
 * <pre>
 * 1. 只有配置显式打开时才创建 Consumer。
 * 2. 使用不提交 Offset 的拉取器。
 * 3. 默认不启动后台循环，避免在可靠性决策完成前持续消费。
 * 4. Writer 使用容器里唯一的 WriterStage。消费关闭时不关闭 Writer。
 * </pre>
 */
@Configuration
@EnableConfigurationProperties(WorkerKafkaConsumptionProperties.class)
@Import(DorisWriterConfiguration.class)
public class WorkerKafkaConsumptionConfiguration {

    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(prefix = "mtx.rdp.kafka.consumer", name = "enabled", havingValue = "true")
    public WorkerKafkaConsumption workerKafkaConsumption(
            WorkerKafkaConsumptionProperties properties,
            WriterStage writer,
            ObjectProvider<ByteConsumerOpener> openers) {
        properties.requireReady();
        Properties client = KafkaConsumerConfigurations.byteConsumer(
                properties.getBootstrapServers(),
                properties.getGroupId(),
                properties.getMaxPollRecords(),
                (int) properties.getRequestTimeout().toMillis());
        client.put(ConsumerConfig.CLIENT_ID_CONFIG, properties.getClientId());
        ByteConsumerOpener opener = openers.getIfAvailable(
                () -> WorkerKafkaConsumptionConfiguration::openKafkaConsumer);
        Consumer<byte[], byte[]> consumer = opener.open(client);
        try {
            NonCommittingKafkaPoller poller = new NonCommittingKafkaPoller(consumer, properties.getTopic());
            PipelineMessageHandler handler = new PipelineMessageHandler(pipeline(writer), properties.getSourceName());
            return new WorkerKafkaConsumption(poller, handler, properties);
        } catch (RuntimeException failure) {
            try {
                consumer.close();
            } catch (RuntimeException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    /**
     * 测试可以提供自己的打开方式。没有提供时才创建真实 Kafka 客户端。
     */
    @FunctionalInterface
    public interface ByteConsumerOpener {

        Consumer<byte[], byte[]> open(Properties clientProperties);
    }

    private static Consumer<byte[], byte[]> openKafkaConsumer(Properties clientProperties) {
        return new KafkaConsumer<>(clientProperties);
    }

    private static SinglePassPipeline pipeline(WriterStage writer) {
        if (writer == null) {
            throw new IllegalStateException("Pipeline Writer 未装配");
        }
        return new SinglePassPipeline(
                new InMemoryMessageConnector(),
                new Utf8StructureTransform(),
                new RequiredStructureCheck(),
                writer);
    }
}
