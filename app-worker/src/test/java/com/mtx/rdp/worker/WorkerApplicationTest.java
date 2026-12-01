package com.mtx.rdp.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mtx.rdp.common.PlatformConfigurationException;
import com.mtx.rdp.core.pipeline.WriterStage;
import com.mtx.rdp.worker.exec.WorkerTaskExecution;
import com.mtx.rdp.writer.doris.DorisStructuredRecordWriter;
import com.mtx.rdp.writer.memory.InMemoryRecordWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.actuate.health.HealthEndpoint;
import org.springframework.boot.actuate.health.Status;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

@SpringBootTest
@ActiveProfiles("company")
@ExtendWith(ExplicitLocalFallbackExtension.class)
@TestPropertySource(properties = {
        "mtx.rdp.exec.enabled=false",
        "mtx.rdp.dev.mysql.username=dev_only_user",
        "mtx.rdp.dev.mysql.password=invalid-example",
        "mtx.rdp.dev.doris.username=dev_only_user",
        "mtx.rdp.dev.doris.password=invalid-example"
})
class WorkerApplicationTest {

    @Autowired
    private Environment environment;

    @Autowired
    private HealthEndpoint healthEndpoint;

    @Autowired
    private WorkerDevInfrastructureProperties devInfrastructure;

    @Autowired
    private ObjectProvider<WorkerTaskExecution> taskExecutions;

    @Autowired
    private ObjectProvider<DorisStructuredRecordWriter> dorisWriters;

    @Autowired
    private ObjectProvider<WriterStage> pipelineWriters;

    @Test
    void startsWorkerApplication() {
        assertEquals(WorkerApplication.APPLICATION_NAME, environment.getProperty("spring.application.name"));
        assertEquals("worker", environment.getProperty("mtx.rdp.role"));
        assertEquals(Status.UP, healthEndpoint.health().getStatus());
        assertEquals("COMPANY", devInfrastructure.getPlacement());
        assertEquals("192.168.1.50", devInfrastructure.getMysql().getHost());
        assertEquals("192.168.1.51:9092", devInfrastructure.getKafka().getBootstrapServers());
        assertEquals("192.168.1.50:8040,192.168.1.51:8040", devInfrastructure.getDoris().getBeAllowlist());
        assertFalse(devInfrastructure.getMysql().getHost().isBlank());
        assertTrue(devInfrastructure.getMysql().getPort() > 0);
        assertFalse(devInfrastructure.getKafka().getBootstrapServers().isBlank());
        assertFalse(devInfrastructure.getDoris().getBeAllowlist().isBlank());
        assertFalse(devInfrastructure.publicDescription().contains("invalid-example"));
        assertFalse(devInfrastructure.publicDescription().contains("dev_only_user"));
        assertTrue(taskExecutions.stream().findAny().isEmpty());
        assertEquals("false", environment.getProperty("mtx.rdp.doris.writer.enabled"));
        assertTrue(dorisWriters.stream().findAny().isEmpty());
        assertInstanceOf(InMemoryRecordWriter.class, pipelineWriters.getIfAvailable());
    }

    @Test
    void rejectsAdminRoleOnWorkerProcess() {
        RuntimeException failure = assertThrows(RuntimeException.class, () -> {
            try (ConfigurableApplicationContext context = new SpringApplicationBuilder(WorkerApplication.class)
                    .run("--mtx.rdp.exec.enabled=false", "--mtx.rdp.role=admin")) {
                context.stop();
            }
        });

        assertInstanceOf(PlatformConfigurationException.class, rootCause(failure));
    }

    private static Throwable rootCause(Throwable failure) {
        Throwable current = failure;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current;
    }
}
