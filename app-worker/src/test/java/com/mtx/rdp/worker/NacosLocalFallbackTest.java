package com.mtx.rdp.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import com.mtx.rdp.common.NacosConfigNames;
import com.mtx.rdp.common.PlatformConfigurationException;
import com.mtx.rdp.common.RuntimeEnvironment;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.PropertySource;

class NacosLocalFallbackTest {

    @BeforeEach
    @AfterEach
    void clearFallback() {
        System.clearProperty(RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE);
    }

    @Test
    void companyWithoutFallbackDoesNotStartFromLocalYaml() throws Exception {
        PlatformConfigurationException failure = rootFailure(join("--spring.profiles.active=company", devArgs()));
        assertTrue(failure.getMessage().contains("不一致"));
    }

    @Test
    void localWithoutFallbackDoesNotStartFromLocalYaml() {
        PlatformConfigurationException failure = rootFailure(join("--spring.profiles.active=local", devArgs()));
        assertTrue(failure.getMessage().contains("不一致"));
    }

    @Test
    void companyExplicitFallbackStartsWithoutNacos() throws Exception {
        System.setProperty(RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE, "true");
        clearLogs();
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(WorkerApplication.class)
                .run(join("--spring.profiles.active=company", devArgs()))) {
            assertEquals("worker", context.getEnvironment().getProperty("mtx.rdp.role"));
            assertEquals("false", context.getEnvironment().getProperty("spring.cloud.nacos.config.enabled"));
            assertFalse(hasRemoteSource(context));
        }
        String logs = logs();
        assertFalse(logs.contains("9848"));
        assertFalse(logs.contains("Fail to connect"));
    }

    @Test
    void localExplicitFallbackStartsWithoutNacos() throws Exception {
        System.setProperty(RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE, "true");
        clearLogs();
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(WorkerApplication.class)
                .run(join("--spring.profiles.active=local", devArgs()))) {
            assertEquals("LOCAL", context.getEnvironment().getProperty("mtx.rdp.dev.placement"));
            assertFalse(hasRemoteSource(context));
        }
        assertFalse(logs().contains("9848"));
    }

    @Test
    void deploymentProfilesRejectFallback() {
        System.setProperty(RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE, "true");
        for (String profile : new String[] {"development", "test", "production"}) {
            PlatformConfigurationException failure = rootFailure("--spring.profiles.active=" + profile);
            assertEquals(NacosLocalFallbackEnvironmentPostProcessor.REJECTED, failure.getMessage());
        }
    }

    @Test
    void mixedProfilesRejectFallback() {
        System.setProperty(RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE, "true");
        PlatformConfigurationException failure = rootFailure("--spring.profiles.active=company,development");
        assertEquals(NacosLocalFallbackEnvironmentPostProcessor.REJECTED, failure.getMessage());
    }

    private static boolean hasRemoteSource(ConfigurableApplicationContext context) {
        for (PropertySource<?> source : context.getEnvironment().getPropertySources()) {
            if (source.getName().startsWith(NacosConfigNames.GROUP + "@")) {
                return true;
            }
        }
        return false;
    }

    private static String[] devArgs() {
        return new String[] {
                "--mtx.rdp.dev.mysql.username=dev_only_user",
                "--mtx.rdp.dev.mysql.password=invalid-example",
                "--mtx.rdp.dev.doris.username=dev_only_user",
                "--mtx.rdp.dev.doris.password=invalid-example"
        };
    }

    private static String[] join(String profile, String[] args) {
        String[] result = new String[args.length + 1];
        result[0] = profile;
        System.arraycopy(args, 0, result, 1, args.length);
        return result;
    }

    private static PlatformConfigurationException rootFailure(String... args) {
        RuntimeException failure = assertThrows(RuntimeException.class, () -> {
            try (ConfigurableApplicationContext context = new SpringApplicationBuilder(WorkerApplication.class)
                    .run(args)) {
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

    private static void clearLogs() throws Exception {
        String path = System.getProperty("JM.LOG.PATH");
        if (path == null || !Files.isDirectory(Path.of(path))) {
            return;
        }
        try (var paths = Files.walk(Path.of(path))) {
            for (Path file : paths.filter(Files::isRegularFile).toList()) {
                Files.deleteIfExists(file);
            }
        }
    }

    private static String logs() throws Exception {
        String path = System.getProperty("JM.LOG.PATH");
        if (path == null || !Files.isDirectory(Path.of(path))) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        try (var paths = Files.walk(Path.of(path))) {
            for (Path file : paths.filter(Files::isRegularFile).toList()) {
                text.append(Files.readString(file));
            }
        }
        return text.toString();
    }
}
