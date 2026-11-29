package com.mtx.rdp.worker;

import com.mtx.rdp.common.RuntimeEnvironment;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/**
 * 在 Spring 上下文加载前打开本地回退。只作用于声明了该扩展的测试类。
 */
@Order(Integer.MIN_VALUE)
public class ExplicitLocalFallbackExtension implements BeforeAllCallback, AfterAllCallback {

    @Override
    public void beforeAll(ExtensionContext context) {
        System.setProperty(RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE, "true");
    }

    @Override
    public void afterAll(ExtensionContext context) {
        System.clearProperty(RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE);
    }
}
