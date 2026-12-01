package com.mtx.rdp.worker.doris;

import com.mtx.rdp.writer.doris.DorisStructuredRecordWriter;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Worker 上的 Doris Writer 装配。
 * <pre>
 * 1. 默认关闭。关闭时不创建客户端，也不连接 Doris。
 * 2. 打开后只创建 Writer。不把它接进 DEV_ONLY 或 Kafka 的内存 Pipeline。
 * 3. 账号、密码、库名和表名都来自配置，本类不提供默认目标。
 * </pre>
 */
@Configuration
@EnableConfigurationProperties(DorisWriterProperties.class)
public class DorisWriterConfiguration {

    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(prefix = "mtx.rdp.doris.writer", name = "enabled", havingValue = "true")
    public DorisStructuredRecordWriter dorisStructuredRecordWriter(DorisWriterProperties properties) {
        return DorisStructuredRecordWriter.open(properties.toSettings());
    }
}
