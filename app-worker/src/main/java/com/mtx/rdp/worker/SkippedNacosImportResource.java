package com.mtx.rdp.worker;

import org.springframework.boot.context.config.ConfigDataResource;

/**
 * 显式本地回退使用的配置位置。
 * 它只占住非 optional 导入，加载时不连接 Nacos。
 */
public final class SkippedNacosImportResource extends ConfigDataResource {

    private final String location;

    public SkippedNacosImportResource(String location) {
        this.location = location;
    }

    public String getLocation() {
        return location;
    }
}
