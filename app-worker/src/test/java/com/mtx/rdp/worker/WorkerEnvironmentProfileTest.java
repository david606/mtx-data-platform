package com.mtx.rdp.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mtx.rdp.common.PlatformConfigurationException;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

@ExtendWith(ExplicitLocalFallbackExtension.class)
class WorkerEnvironmentProfileTest {

    @Test
    void missingProfileFailsAndDoesNotUseCompany() {
        PlatformConfigurationException exception = rootConfigurationFailure("--spring.profiles.active=");
        assertEquals("未选择开发环境 company 或 local，拒绝启动", exception.getMessage());
        assertFalse(exception.getMessage().contains("192.168.1.50"));
    }

    @Test
    void companyAndLocalTogetherAreRejected() {
        String previous = System.getProperty(com.mtx.rdp.common.RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE);
        System.clearProperty(com.mtx.rdp.common.RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE);
        try {
            PlatformConfigurationException exception = rootConfigurationFailure(
                    "--spring.profiles.active=company,local",
                    "--mtx.rdp.dev.mysql.username=dev_only_user",
                    "--mtx.rdp.dev.mysql.password=invalid-example",
                    "--mtx.rdp.dev.doris.username=dev_only_user",
                    "--mtx.rdp.dev.doris.password=invalid-example");
            assertEquals("不能同时激活 company 和 local", exception.getMessage());
        } finally {
            restoreFallback(previous);
        }
    }

    @Test
    void localRejectsCompanyHostAndCompanyBackend() {
        PlatformConfigurationException host = rootConfigurationFailure(
                "--spring.profiles.active=local",
                "--mtx.rdp.dev.mysql.username=dev_only_user",
                "--mtx.rdp.dev.mysql.password=invalid-example",
                "--mtx.rdp.dev.doris.username=dev_only_user",
                "--mtx.rdp.dev.doris.password=invalid-example",
                "--mtx.rdp.dev.mysql.host=192.168.1.50");
        assertEquals("local 的 MySQL 只能使用 127.0.0.1", host.getMessage());
        assertFalse(host.getMessage().contains("invalid-example"));

        PlatformConfigurationException backend = rootConfigurationFailure(
                "--spring.profiles.active=local",
                "--mtx.rdp.dev.mysql.username=dev_only_user",
                "--mtx.rdp.dev.mysql.password=invalid-example",
                "--mtx.rdp.dev.doris.username=dev_only_user",
                "--mtx.rdp.dev.doris.password=invalid-example",
                "--mtx.rdp.dev.doris.be-allowlist=127.0.0.1:8040,192.168.1.52:8040");
        assertEquals("local 的 Doris BE 只能使用 127.0.0.1", backend.getMessage());

        PlatformConfigurationException ods = rootConfigurationFailure(
                "--spring.profiles.active=local",
                "--mtx.rdp.dev.mysql.username=dev_only_user",
                "--mtx.rdp.dev.mysql.password=invalid-example",
                "--mtx.rdp.dev.doris.username=dev_only_user",
                "--mtx.rdp.dev.doris.password=invalid-example",
                "--mtx.rdp.ods.ingestion.doris-be-allowlist=192.168.1.50:8040");
        assertEquals("local 的 ODS Doris BE 只能使用 127.0.0.1", ods.getMessage());
    }

    private static void restoreFallback(String previous) {
        if (previous == null) {
            System.clearProperty(com.mtx.rdp.common.RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE);
        } else {
            System.setProperty(com.mtx.rdp.common.RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE, previous);
        }
    }

    @Test
    void missingPasswordFails() {
        PlatformConfigurationException exception = rootConfigurationFailure(
                "--spring.profiles.active=company",
                "--mtx.rdp.dev.mysql.username=dev_only_user",
                "--mtx.rdp.dev.mysql.password=",
                "--mtx.rdp.dev.doris.username=dev_only_user",
                "--mtx.rdp.dev.doris.password=invalid-example");
        assertEquals("MySQL 密码不能为空", exception.getMessage());
    }

    private static PlatformConfigurationException rootConfigurationFailure(String... args) {
        String[] guarded = new String[args.length + 1];
        guarded[0] = "--mtx.rdp.exec.enabled=false";
        System.arraycopy(args, 0, guarded, 1, args.length);
        RuntimeException failure = assertThrows(RuntimeException.class, () -> {
            try (ConfigurableApplicationContext context = new SpringApplicationBuilder(WorkerApplication.class)
                    .run(guarded)) {
                context.stop();
            }
        });
        Throwable root = failure;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        assertInstanceOf(PlatformConfigurationException.class, root);
        return (PlatformConfigurationException) root;
    }

    @Nested
    @SpringBootTest
    @ActiveProfiles("local")
    @TestPropertySource(properties = {
            "mtx.rdp.exec.enabled=false",
            "mtx.rdp.dev.mysql.username=dev_only_user",
            "mtx.rdp.dev.mysql.password=invalid-example",
            "mtx.rdp.dev.doris.username=dev_only_user",
            "mtx.rdp.dev.doris.password=invalid-example"
    })
    class LocalProfile {

        @Autowired
        private WorkerDevInfrastructureProperties devInfrastructure;

        @Test
        void bindsLoopbackAndNotCompanyBe() {
            assertEquals("LOCAL", devInfrastructure.getPlacement());
            assertEquals("127.0.0.1", devInfrastructure.getMysql().getHost());
            assertEquals("127.0.0.1:9092", devInfrastructure.getKafka().getBootstrapServers());
            assertEquals("127.0.0.1:8040", devInfrastructure.getDoris().getBeAllowlist());
            assertFalse(devInfrastructure.publicDescription().contains("192.168."));
            assertFalse(devInfrastructure.getMysql().getHost().isBlank());
            assertTrue(devInfrastructure.getMysql().getPort() > 0);
            assertFalse(devInfrastructure.getKafka().getBootstrapServers().isBlank());
            assertFalse(devInfrastructure.getDoris().getBeAllowlist().isBlank());
            assertFalse(devInfrastructure.publicDescription().contains("invalid-example"));
        }
    }
}
