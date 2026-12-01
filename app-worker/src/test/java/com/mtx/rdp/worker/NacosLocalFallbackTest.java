package com.mtx.rdp.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import com.mtx.rdp.common.NacosConfigNames;
import com.mtx.rdp.common.PlatformConfigurationException;
import com.mtx.rdp.common.RuntimeEnvironment;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.EnumerablePropertySource;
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
        assertEquals(RuntimeEnvironment.LOCAL_ISOLATION_REQUIRED, failure.getMessage());
        assertFalse(failure.getMessage().contains("192.168.1.50"));
    }

    @Test
    void companyExplicitFallbackStartsWithoutNacos() throws Exception {
        System.setProperty(RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE, "true");
        clearLogs();
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(WorkerApplication.class)
                .run(join("--spring.profiles.active=company", devArgs()))) {
            assertEquals("worker", context.getEnvironment().getProperty("mtx.rdp.role"));
            assertFallbackSource(context);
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
            assertFallbackSource(context);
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

    @Test
    void yamlProfileCannotForgeEarlyFallback() throws Exception {
        Path file = Files.createTempFile("mtx-rdp-yaml-profile-", ".yaml");
        Files.writeString(file, """
                spring:
                  profiles:
                    active: company
                  cloud:
                    nacos:
                      config:
                        enabled: false
                mtx:
                  rdp:
                    nacos:
                      local-fallback-engaged: engaged
                """);
        System.setProperty(RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE, "true");
        try {
            PlatformConfigurationException failure = rootFailure(join(
                    "--spring.config.additional-location=" + file.toUri(), devArgs()));
            assertTrue(failure.getMessage().contains("不一致") || failure.getMessage().contains("未加载远程配置"));
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test
    void commandLineCannotForgeFallbackMarker() {
        String[] args = join("--spring.profiles.active=company", devArgs());
        String[] forged = new String[args.length + 2];
        System.arraycopy(args, 0, forged, 0, args.length);
        forged[args.length] = "--spring.cloud.nacos.config.enabled=false";
        forged[args.length + 1] = "--" + NacosConfigNames.LOCAL_FALLBACK_ENGAGED_KEY + "="
                + NacosConfigNames.LOCAL_FALLBACK_ENGAGED;
        PlatformConfigurationException failure = rootFailure(forged);
        assertTrue(failure.getMessage().contains("不一致") || failure.getMessage().contains("未加载远程配置"));
    }

    @Test
    void environmentVariableFallbackDoesNotUseSystemProperty() throws Exception {
        Path successLog = Path.of("target", "nacos-env-fallback-success");
        ChildProcess success = runChild(successLog, "true", null, devArgsWithProfile("company"));
        assertEquals(0, success.exitCode(), success.output());
        assertTrue(success.output().contains(LocalFallbackProcess.ENGAGED));
        assertFalse(readLogs(successLog).contains("9848"));
        assertFalse(readLogs(successLog).contains("Fail to connect"));

        Path rejectedLog = Path.of("target", "nacos-env-fallback-rejected");
        ChildProcess rejected = runChild(rejectedLog, "false", "true", devArgsWithProfile("company"));
        assertTrue(rejected.exitCode() != 0, rejected.output());
        assertFalse(rejected.output().contains(LocalFallbackProcess.ENGAGED));
        assertTrue(rejected.output().contains("不一致") || rejected.output().contains("未加载远程配置"));
    }

    private static void assertFallbackSource(ConfigurableApplicationContext context) {
        PropertySource<?> source = context.getEnvironment().getPropertySources()
                .get(NacosConfigNames.LOCAL_FALLBACK_SOURCE);
        assertInstanceOf(EnumerablePropertySource.class, source);
        EnumerablePropertySource<?> engaged = (EnumerablePropertySource<?>) source;
        assertEquals("false", String.valueOf(engaged.getProperty("spring.cloud.nacos.config.enabled")));
        assertEquals(NacosConfigNames.LOCAL_FALLBACK_ENGAGED, String.valueOf(
                engaged.getProperty(NacosConfigNames.LOCAL_FALLBACK_ENGAGED_KEY)));
    }

    private static String[] devArgsWithProfile(String profile) {
        return join("--spring.profiles.active=" + profile, devArgs());
    }

    private static ChildProcess runChild(
            Path logDirectory, String environmentValue, String systemProperty, String[] appArgs) throws Exception {
        Files.createDirectories(logDirectory);
        try (var paths = Files.walk(logDirectory)) {
            for (Path file : paths.filter(Files::isRegularFile).toList()) {
                Files.deleteIfExists(file);
            }
        }
        Path output = logDirectory.resolve("process.out");
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.add("-Dfile.encoding=UTF-8");
        command.add("-DJM.LOG.PATH=" + logDirectory.toAbsolutePath());
        if (systemProperty != null) {
            command.add("-D" + RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE + "=" + systemProperty);
        }
        command.add("-cp");
        command.add(System.getProperty("java.class.path"));
        command.add(LocalFallbackProcess.class.getName());
        command.addAll(List.of(appArgs));
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.environment().put(RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE, environmentValue);
        builder.redirectErrorStream(true);
        builder.redirectOutput(output.toFile());
        Process process = builder.start();
        boolean finished = process.waitFor(90, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
        }
        String text = Files.exists(output) ? Files.readString(output) : "";
        return new ChildProcess(finished ? process.exitValue() : -1, text);
    }

    private static String readLogs(Path directory) throws Exception {
        if (!Files.isDirectory(directory)) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        try (var paths = Files.walk(directory)) {
            for (Path file : paths.filter(Files::isRegularFile).toList()) {
                if (file.getFileName().toString().endsWith(".out")) {
                    continue;
                }
                text.append(Files.readString(file));
            }
        }
        return text.toString();
    }

    private record ChildProcess(int exitCode, String output) {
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
                "--mtx.rdp.exec.enabled=false",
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
