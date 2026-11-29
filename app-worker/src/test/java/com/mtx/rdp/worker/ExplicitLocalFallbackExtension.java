package com.mtx.rdp.worker;

import com.mtx.rdp.common.RuntimeEnvironment;

import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ExtensionContext.Namespace;
import org.junit.jupiter.api.extension.ExtensionContext.Store;
import org.springframework.test.context.ActiveProfiles;

/**
 * 在 Spring 启动前打开本地回退，并把测试类上的 Profile 写成系统属性。
 * 上下文在 BeforeEach 之前加载，早期回退开关看不见 @ActiveProfiles 本身。
 */
@Order(Integer.MIN_VALUE)
public class ExplicitLocalFallbackExtension implements BeforeAllCallback, AfterAllCallback {

    private static final Namespace NAMESPACE = Namespace.create(ExplicitLocalFallbackExtension.class);
    private static final String PREVIOUS_FALLBACK = "previousFallback";
    private static final String PREVIOUS_PROFILE = "previousProfile";
    private static final String ABSENT = "\u0000";

    @Override
    public void beforeAll(ExtensionContext context) {
        Store store = context.getStore(NAMESPACE);
        store.put(PREVIOUS_FALLBACK, stored(System.getProperty(RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE)));
        store.put(PREVIOUS_PROFILE, stored(System.getProperty("spring.profiles.active")));
        System.setProperty(RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE, "true");
        String profiles = declaredProfiles(context.getTestClass().orElse(null));
        if (profiles != null) {
            System.setProperty("spring.profiles.active", profiles);
        }
    }

    @Override
    public void afterAll(ExtensionContext context) {
        Store store = context.getStore(NAMESPACE);
        restore(RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE, store.get(PREVIOUS_FALLBACK, String.class));
        restore("spring.profiles.active", store.get(PREVIOUS_PROFILE, String.class));
    }

    private static String stored(String value) {
        return value == null ? ABSENT : value;
    }

    private static void restore(String name, String previous) {
        if (previous == null || ABSENT.equals(previous)) {
            System.clearProperty(name);
        } else {
            System.setProperty(name, previous);
        }
    }

    private static String declaredProfiles(Class<?> type) {
        while (type != null) {
            ActiveProfiles annotation = type.getAnnotation(ActiveProfiles.class);
            if (annotation != null && annotation.value().length > 0) {
                return String.join(",", annotation.value());
            }
            type = type.getEnclosingClass();
        }
        return null;
    }
}
