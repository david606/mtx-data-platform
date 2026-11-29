package com.mtx.rdp.worker;

import java.util.ArrayList;
import java.util.List;

import com.alibaba.cloud.nacos.configdata.NacosConfigDataLocationResolver;
import com.alibaba.cloud.nacos.configdata.NacosConfigDataResource;
import com.mtx.rdp.common.PlatformConfigurationException;
import com.mtx.rdp.common.RuntimeEnvironment;

import org.springframework.boot.context.config.ConfigDataLocation;
import org.springframework.boot.context.config.ConfigDataLocationResolver;
import org.springframework.boot.context.config.ConfigDataLocationResolverContext;
import org.springframework.boot.context.config.ConfigDataResource;
import org.springframework.boot.context.config.Profiles;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.logging.DeferredLogFactory;

/**
 * Nacos 导入位置解析
 * <pre>
 * 1. Spring Boot 3.5.16 在确定 Profile 之后才解析导入，此时才能看到启动参数和 application.yml。
 * 2. 使用 mtx-rdp-nacos:，避免官方解析器在地址为空时连接 127.0.0.1:8848。
 * 3. 跳过连接时返回已加载位置，避免非 optional 导入被当成缺失。
 * </pre>
 */
public class LocalFallbackNacosLocationResolver implements ConfigDataLocationResolver<ConfigDataResource> {

    private static final String PREFIX = "mtx-rdp-nacos:";

    private final NacosConfigDataLocationResolver delegate;

    public LocalFallbackNacosLocationResolver(DeferredLogFactory logFactory) {
        this.delegate = new NacosConfigDataLocationResolver(logFactory);
    }

    @Override
    public boolean isResolvable(ConfigDataLocationResolverContext context, ConfigDataLocation location) {
        return location.hasPrefix(PREFIX);
    }

    /**
     * Profile 尚未确定，返回空列表并且不连接。
     */
    @Override
    public List<ConfigDataResource> resolve(
            ConfigDataLocationResolverContext context, ConfigDataLocation location) {
        return List.of();
    }

    /**
     * 按环境决定连接或跳过
     * <pre>
     * 1. 未知 Profile，或 company、local 已显式要求回退时，返回跳过位置。
     * 2. 其余情况要求地址、Namespace、用户名和口令都有值，再委托官方解析器。
     * 3. 官方调用的异常消息若含口令或访问令牌，改写成固定失败，不再附带原因。
     * </pre>
     */
    @Override
    public List<ConfigDataResource> resolveProfileSpecific(
            ConfigDataLocationResolverContext context, ConfigDataLocation location, Profiles profiles) {
        List<String> activeProfiles = List.copyOf(profiles.getActive());
        if (skipConnection(activeProfiles)) {
            return List.of(new SkippedNacosImportResource(location.toString()));
        }
        Binder binder = context.getBinder();
        requireText(binder, "spring.cloud.nacos.config.server-addr", "Nacos 服务地址未配置");
        requireText(binder, "spring.cloud.nacos.config.namespace", "Nacos Namespace 未配置");
        requireText(binder, "spring.cloud.nacos.config.username", "Nacos 用户名未配置");
        String password = requireText(binder, "spring.cloud.nacos.config.password", "Nacos 口令未配置");
        try {
            ConfigDataLocation remoteLocation = ConfigDataLocation.of(
                    (location.isOptional() ? "optional:" : "")
                            + "nacos:" + location.getNonPrefixedValue(PREFIX));
            List<NacosConfigDataResource> remote = delegate.resolveProfileSpecific(
                    context, remoteLocation, profiles);
            return new ArrayList<>(remote);
        } catch (RuntimeException failure) {
            if (mentionsSecret(failure, password)) {
                throw new PlatformConfigurationException("读取 Nacos 配置失败");
            }
            throw failure;
        }
    }

    /**
     * 未知 Profile 先跳过连接。
     * 已知环境只有 company 或 local 且显式要求回退时才跳过。
     */
    private static boolean skipConnection(List<String> activeProfiles) {
        if (activeProfiles.stream().noneMatch(LocalFallbackNacosLocationResolver::isKnownProfile)) {
            return true;
        }
        return RuntimeEnvironment.localFallbackPermitted(activeProfiles)
                && RuntimeEnvironment.localFallbackRequested();
    }

    private static boolean isKnownProfile(String profile) {
        return RuntimeEnvironment.PROFILE_DEVELOPMENT.equals(profile)
                || RuntimeEnvironment.PROFILE_TEST.equals(profile)
                || RuntimeEnvironment.PROFILE_PRODUCTION.equals(profile)
                || RuntimeEnvironment.PROFILE_COMPANY.equals(profile)
                || RuntimeEnvironment.PROFILE_LOCAL.equals(profile);
    }

    private static String requireText(Binder binder, String name, String message) {
        String value = binder.bind(name, String.class).orElse("");
        if (value.isBlank()) {
            throw new PlatformConfigurationException(message);
        }
        return value;
    }

    /**
     * 判断异常链是否带有口令或访问令牌。
     * 命中后由调用方丢掉原因链。
     */
    private static boolean mentionsSecret(Throwable failure, String password) {
        Throwable current = failure;
        while (current != null) {
            String message = current.getMessage();
            if (message != null
                    && (message.contains("password=")
                    || message.contains("accessToken=")
                    || (!password.isBlank() && message.contains(password)))) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
