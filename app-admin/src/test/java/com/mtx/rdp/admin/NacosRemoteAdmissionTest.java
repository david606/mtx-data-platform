package com.mtx.rdp.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

import com.alibaba.cloud.nacos.NacosPropertySourceRepository;
import com.alibaba.cloud.nacos.client.NacosPropertySource;
import com.alibaba.nacos.api.NacosFactory;
import com.alibaba.nacos.api.config.ConfigService;
import com.alibaba.nacos.api.exception.NacosException;
import com.mtx.rdp.common.NacosConfigNames;
import com.mtx.rdp.common.PlatformConfigurationException;
import com.mtx.rdp.common.RuntimeEnvironment;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;

class NacosRemoteAdmissionTest {

    private static TemporaryNacos nacos;

    @BeforeAll
    static void startNacos() throws Exception {
        System.clearProperty(RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE);
        nacos = TemporaryNacos.start();
    }

    @AfterAll
    static void stopNacos() {
        if (nacos != null) {
            nacos.close();
        }
        resetNacosClient();
    }

    @AfterEach
    void resetClient() {
        resetNacosClient();
        Thread.currentThread().setContextClassLoader(NacosRemoteAdmissionTest.class.getClassLoader());
        System.clearProperty(NacosConfigNames.SOURCE_KEY);
        System.clearProperty(RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE);
    }

    @Test
    void dataIdPermissionsFollowTheAccount() throws Exception {
        assertNotNull(read(nacos.adminUsername, nacos.adminPasswordForApp, NacosConfigNames.COMMON_DATA_ID));
        assertNotNull(read(nacos.adminUsername, nacos.adminPasswordForApp, NacosConfigNames.ADMIN_DATA_ID));
        assertDenied(nacos.adminUsername, nacos.adminPasswordForApp, NacosConfigNames.WORKER_DATA_ID);
        assertNotNull(read(nacos.workerUsername, nacos.workerPasswordForApp, NacosConfigNames.COMMON_DATA_ID));
        assertNotNull(read(nacos.workerUsername, nacos.workerPasswordForApp, NacosConfigNames.WORKER_DATA_ID));
        assertDenied(nacos.workerUsername, nacos.workerPasswordForApp, NacosConfigNames.ADMIN_DATA_ID);
    }

    @Test
    void remoteValuesOverrideCommonAndDoNotListen() throws Exception {
        try (ConfigurableApplicationContext context = start(
                nacos.adminUsername, nacos.adminPasswordForApp, nacos.namespace, "development")) {
            assertEquals("admin", context.getEnvironment().getProperty("mtx.rdp.sample.owner"));
            assertEquals("from-common", context.getEnvironment().getProperty("mtx.rdp.sample.shared"));
            assertEquals("common", marker(context, NacosConfigNames.COMMON_DATA_ID));
            assertEquals("admin", marker(context, NacosConfigNames.ADMIN_DATA_ID));
            assertEquals("false", context.getEnvironment().getProperty("spring.cloud.nacos.config.refresh-enabled"));
            assertFalse(hasSource(context, NacosConfigNames.WORKER_DATA_ID));
            for (NacosPropertySource source : NacosPropertySourceRepository.getAll()) {
                assertFalse(source.isRefreshable());
            }
        }
        Thread.sleep(2000);
        String logs = logs();
        assertFalse(logs.contains("Listening config"));
        assertFalse(logs.contains("ConfigBatchListenRequest"));
        assertSecretsAbsent();
    }

    @Test
    void missingCommonFails() throws Exception {
        nacos.delete(nacos.namespace, NacosConfigNames.COMMON_DATA_ID);
        try {
            PlatformConfigurationException failure = rootFailure(startArgs(
                    nacos.adminUsername, nacos.adminPasswordForApp, nacos.namespace, "development"));
            assertTrue(failure.getMessage().contains(NacosConfigNames.propertySourceName(NacosConfigNames.COMMON_DATA_ID)));
        } finally {
            nacos.publish(nacos.namespace, NacosConfigNames.COMMON_DATA_ID, commonDocument());
        }
    }

    @Test
    void missingAdminDataIdFails() throws Exception {
        nacos.delete(nacos.namespace, NacosConfigNames.ADMIN_DATA_ID);
        try {
            PlatformConfigurationException failure = rootFailure(startArgs(
                    nacos.adminUsername, nacos.adminPasswordForApp, nacos.namespace, "development"));
            assertTrue(failure.getMessage().contains(NacosConfigNames.propertySourceName(NacosConfigNames.ADMIN_DATA_ID)));
        } finally {
            nacos.publish(nacos.namespace, NacosConfigNames.ADMIN_DATA_ID, adminDocument());
        }
    }

    @Test
    void emptyDocumentFails() throws Exception {
        nacos.publish(nacos.namespace, NacosConfigNames.ADMIN_DATA_ID, "# empty\n");
        try {
            PlatformConfigurationException failure = rootFailure(startArgs(
                    nacos.adminUsername, nacos.adminPasswordForApp, nacos.namespace, "development"));
            assertTrue(failure.getMessage().contains(NacosConfigNames.propertySourceName(NacosConfigNames.ADMIN_DATA_ID)));
        } finally {
            nacos.publish(nacos.namespace, NacosConfigNames.ADMIN_DATA_ID, adminDocument());
        }
    }

    @Test
    void wrongCommonMarkerFails() throws Exception {
        nacos.publish(nacos.namespace, NacosConfigNames.COMMON_DATA_ID, "mtx:\n  rdp:\n    config:\n      source: admin\n");
        try {
            PlatformConfigurationException failure = rootFailure(startArgs(
                    nacos.adminUsername, nacos.adminPasswordForApp, nacos.namespace, "development"));
            assertTrue(failure.getMessage().contains("缺少来源标记"));
            assertTrue(failure.getMessage().contains(NacosConfigNames.SOURCE_COMMON));
        } finally {
            nacos.publish(nacos.namespace, NacosConfigNames.COMMON_DATA_ID, commonDocument());
        }
    }

    @Test
    void wrongApplicationMarkerFails() throws Exception {
        nacos.publish(nacos.namespace, NacosConfigNames.ADMIN_DATA_ID, commonDocument());
        try {
            PlatformConfigurationException failure = rootFailure(startArgs(
                    nacos.adminUsername, nacos.adminPasswordForApp, nacos.namespace, "development"));
            assertTrue(failure.getMessage().contains("缺少来源标记"));
            assertTrue(failure.getMessage().contains(NacosConfigNames.SOURCE_ADMIN));
        } finally {
            nacos.publish(nacos.namespace, NacosConfigNames.ADMIN_DATA_ID, adminDocument());
        }
    }

    @Test
    void localPropertyCannotForgeRemoteMarker() throws Exception {
        nacos.delete(nacos.namespace, NacosConfigNames.COMMON_DATA_ID);
        System.setProperty(NacosConfigNames.SOURCE_KEY, NacosConfigNames.SOURCE_COMMON);
        try {
            PlatformConfigurationException failure = rootFailure(startArgs(
                    nacos.adminUsername, nacos.adminPasswordForApp, nacos.namespace, "development"));
            assertTrue(failure.getMessage().contains("未加载远程配置"));
        } finally {
            nacos.publish(nacos.namespace, NacosConfigNames.COMMON_DATA_ID, commonDocument());
        }
    }

    @Test
    void commandLineCannotForgeRemoteMarker() throws Exception {
        nacos.delete(nacos.namespace, NacosConfigNames.COMMON_DATA_ID);
        try {
            String[] args = startArgs(nacos.adminUsername, nacos.adminPasswordForApp, nacos.namespace, "development");
            String[] forged = new String[args.length + 1];
            System.arraycopy(args, 0, forged, 0, args.length);
            forged[args.length] = "--" + NacosConfigNames.SOURCE_KEY + "=" + NacosConfigNames.SOURCE_COMMON;
            PlatformConfigurationException failure = rootFailure(forged);
            assertTrue(failure.getMessage().contains("未加载远程配置"));
        } finally {
            nacos.publish(nacos.namespace, NacosConfigNames.COMMON_DATA_ID, commonDocument());
        }
    }

    @Test
    void namespaceMustMatchProfile() throws Exception {
        nacos.prepareReadableNamespace(
                RuntimeEnvironment.NAMESPACE_TEST,
                "admin-reader-role",
                new String[] {NacosConfigNames.COMMON_DATA_ID, NacosConfigNames.ADMIN_DATA_ID});
        PlatformConfigurationException failure = rootFailure(startArgs(
                nacos.adminUsername, nacos.adminPasswordForApp, RuntimeEnvironment.NAMESPACE_TEST, "development"));
        assertTrue(failure.getMessage().contains("不一致"));
        assertTrue(failure.getMessage().contains(RuntimeEnvironment.NAMESPACE_TEST));
    }

    @Test
    void refreshCannotBeEnabled() {
        String[] args = startArgs(nacos.adminUsername, nacos.adminPasswordForApp, nacos.namespace, "development");
        String[] withRefresh = new String[args.length + 1];
        System.arraycopy(args, 0, withRefresh, 0, args.length);
        withRefresh[args.length] = "--spring.cloud.nacos.config.refresh-enabled=true";
        PlatformConfigurationException failure = rootFailure(withRefresh);
        assertEquals("Nacos 动态刷新必须关闭", failure.getMessage());
    }

    @Test
    void connectionFailureDoesNotLogPassword() throws Exception {
        String password = "connection-secret-value";
        RuntimeException failure = assertThrows(RuntimeException.class, () -> {
            try (ConfigurableApplicationContext context = new SpringApplicationBuilder(AdminApplication.class).run(
                    "--spring.profiles.active=development",
                    "--spring.cloud.nacos.config.server-addr=127.0.0.1:1",
                    "--spring.cloud.nacos.config.namespace=" + nacos.namespace,
                    "--spring.cloud.nacos.config.username=admin-reader",
                    "--spring.cloud.nacos.config.password=" + password)) {
                context.stop();
            }
        });
        Throwable root = rootOf(failure);
        assertInstanceOf(PlatformConfigurationException.class, root);
        assertTrue(root.getMessage().contains("未加载远程配置"));
        String stack = stackTrace(failure);
        assertTrue(stack.contains("NacosRemoteAdmissionEnvironmentPostProcessor.postProcessEnvironment"));
        assertFalse(stack.contains("finishBeanFactoryInitialization"));
        String logs = logs();
        assertFalse(logs.contains(password));
        assertFalse(logs.contains("password="));
        assertFalse(logs.contains("accessToken="));
        assertTrue(logs.contains("Fail to connect")
                || logs.contains("Error getting properties")
                || logs.contains("Server check fail")
                || logs.contains("Connection refused"));
    }

    @Test
    void loginFailureDoesNotLogPassword() throws Exception {
        String password = "login-secret-value";
        assertThrows(RuntimeException.class, () -> {
            try (ConfigurableApplicationContext context = new SpringApplicationBuilder(AdminApplication.class).run(
                    "--spring.profiles.active=development",
                    "--spring.cloud.nacos.config.server-addr=" + nacos.serverAddr(),
                    "--spring.cloud.nacos.config.namespace=" + nacos.namespace,
                    "--spring.cloud.nacos.config.username=" + nacos.adminUsername,
                    "--spring.cloud.nacos.config.password=" + password)) {
                context.stop();
            }
        });
        String logs = logs();
        assertFalse(logs.contains(password));
        assertFalse(logs.contains(nacos.adminPasswordForApp));
        assertFalse(logs.contains("password="));
        assertFalse(logs.contains("accessToken="));
        assertFalse(logs.contains("Nacos client key init properties"));
    }

    private static String read(String username, String password, String dataId) throws NacosException {
        ClassLoader applicationLoader = Thread.currentThread().getContextClassLoader();
        Properties properties = clientProperties(username, password, nacos.namespace);
        ConfigService service = NacosFactory.createConfigService(properties);
        try {
            return service.getConfig(dataId, NacosConfigNames.GROUP, 3000);
        } finally {
            service.shutDown();
            Thread.currentThread().setContextClassLoader(applicationLoader);
        }
    }

    private static void assertDenied(String username, String password, String dataId) {
        NacosException failure = assertThrows(NacosException.class, () -> read(username, password, dataId));
        assertTrue(failure.getErrCode() == 403 || String.valueOf(failure.getMessage()).contains("403"));
    }

    private static Properties clientProperties(String username, String password, String namespace) {
        Properties properties = new Properties();
        properties.setProperty("serverAddr", nacos.serverAddr());
        properties.setProperty("namespace", namespace);
        properties.setProperty("username", username);
        properties.setProperty("password", password);
        return properties;
    }

    private static ConfigurableApplicationContext start(
            String username, String password, String namespace, String profile) {
        return new SpringApplicationBuilder(AdminApplication.class)
                .run(startArgs(username, password, namespace, profile));
    }

    private static String[] startArgs(String username, String password, String namespace, String profile) {
        return new String[] {
                "--spring.profiles.active=" + profile,
                "--spring.cloud.nacos.config.server-addr=" + nacos.serverAddr(),
                "--spring.cloud.nacos.config.namespace=" + namespace,
                "--spring.cloud.nacos.config.username=" + username,
                "--spring.cloud.nacos.config.password=" + password
        };
    }

    private static boolean hasSource(ConfigurableApplicationContext context, String dataId) {
        return marker(context, dataId) != null || sourcePresent(context, dataId);
    }

    private static boolean sourcePresent(ConfigurableApplicationContext context, String dataId) {
        String expectedName = NacosConfigNames.propertySourceName(dataId);
        for (PropertySource<?> source : context.getEnvironment().getPropertySources()) {
            if (expectedName.equals(source.getName()) || source.getName().startsWith(expectedName + " ")) {
                return true;
            }
        }
        return false;
    }

    private static String marker(ConfigurableApplicationContext context, String dataId) {
        String expectedName = NacosConfigNames.propertySourceName(dataId);
        for (PropertySource<?> source : context.getEnvironment().getPropertySources()) {
            if (source instanceof EnumerablePropertySource<?> enumerable
                    && (expectedName.equals(source.getName()) || source.getName().startsWith(expectedName + " "))) {
                Object value = enumerable.getProperty(NacosConfigNames.SOURCE_KEY);
                return value == null ? null : String.valueOf(value);
            }
        }
        return null;
    }

    private static Throwable rootOf(Throwable failure) {
        Throwable root = failure;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root;
    }

    private static String stackTrace(Throwable failure) {
        StringBuilder text = new StringBuilder();
        Throwable current = failure;
        while (current != null) {
            for (StackTraceElement element : current.getStackTrace()) {
                text.append(element.getClassName()).append('.').append(element.getMethodName()).append('\n');
            }
            current = current.getCause();
        }
        return text.toString();
    }

    private static PlatformConfigurationException rootFailure(String... args) {
        RuntimeException failure = assertThrows(RuntimeException.class, () -> {
            try (ConfigurableApplicationContext context = new SpringApplicationBuilder(AdminApplication.class)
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

    private static String logs() throws Exception {
        Path directory = Path.of(System.getProperty("JM.LOG.PATH"));
        if (!Files.isDirectory(directory)) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        try (var paths = Files.walk(directory)) {
            for (Path path : paths.filter(Files::isRegularFile).toList()) {
                text.append(Files.readString(path));
            }
        }
        return text.toString();
    }

    private static void assertSecretsAbsent() throws Exception {
        String logs = logs();
        assertFalse(logs.contains(nacos.adminPasswordForApp));
        assertFalse(logs.contains(nacos.workerPasswordForApp));
        assertFalse(logs.contains("password="));
        assertFalse(logs.contains("accessToken="));
        assertFalse(logs.contains("Nacos client key init properties"));
        assertFalse(logs.isBlank());
    }

    private static String commonDocument() {
        return """
                mtx:
                  rdp:
                    config:
                      source: common
                    sample:
                      owner: common
                      shared: from-common
                """;
    }

    private static String adminDocument() {
        return """
                mtx:
                  rdp:
                    config:
                      source: admin
                    sample:
                      owner: admin
                """;
    }

    @SuppressWarnings("unchecked")
    private static void resetNacosClient() {
        try {
            Class<?> manager = Class.forName("com.alibaba.cloud.nacos.NacosConfigManager");
            Field service = manager.getDeclaredField("service");
            service.setAccessible(true);
            Object configService = service.get(null);
            if (configService instanceof ConfigService current) {
                current.shutDown();
            }
            service.set(null, null);
            Field instance = manager.getDeclaredField("INSTANCE");
            instance.setAccessible(true);
            instance.set(null, null);
            Field repository = NacosPropertySourceRepository.class.getDeclaredField("NACOS_PROPERTY_SOURCE_REPOSITORY");
            repository.setAccessible(true);
            ((Map<Object, Object>) repository.get(null)).clear();
        } catch (ReflectiveOperationException | NacosException ignored) {
            // 下一个测试会重新创建客户端。
        }
    }
}
