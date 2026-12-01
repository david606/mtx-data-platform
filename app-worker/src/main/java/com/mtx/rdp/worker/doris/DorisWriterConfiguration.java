package com.mtx.rdp.worker.doris;

import com.mtx.rdp.core.pipeline.WriterStage;
import com.mtx.rdp.writer.doris.DorisStructuredRecordWriter;
import com.mtx.rdp.writer.memory.InMemoryRecordWriter;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Worker 唯一的 Writer 选择。
 * <pre>
 * 1. 默认关闭。关闭时只提供内存 Writer，不创建 Doris HTTP 客户端。
 * 2. 打开时只提供 DorisStructuredRecordWriter。参数不完整直接失败，不回退内存 Writer。
 * 3. 两种 Bean 互斥，由 Spring 容器关闭 Doris Writer。业务阶段不读取这个开关。
 * </pre>
 */
@Configuration
@EnableConfigurationProperties(DorisWriterProperties.class)
public class DorisWriterConfiguration {

    @Bean
    @ConditionalOnProperty(
            prefix = "mtx.rdp.doris.writer",
            name = "enabled",
            havingValue = "false",
            matchIfMissing = true)
    public WriterStage inMemoryRecordWriter() {
        return new InMemoryRecordWriter();
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(prefix = "mtx.rdp.doris.writer", name = "enabled", havingValue = "true")
    public DorisStructuredRecordWriter dorisStructuredRecordWriter(DorisWriterProperties properties) {
        return DorisStructuredRecordWriter.open(properties.toSettings());
    }
}
