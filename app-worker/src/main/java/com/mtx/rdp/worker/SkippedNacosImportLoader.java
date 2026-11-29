package com.mtx.rdp.worker;

import java.util.List;

import org.springframework.boot.context.config.ConfigData;
import org.springframework.boot.context.config.ConfigDataLoader;
import org.springframework.boot.context.config.ConfigDataLoaderContext;

/**
 * 跳过导入的加载器。
 * 返回空配置数据，不产生属性源，也不创建客户端。
 */
public class SkippedNacosImportLoader implements ConfigDataLoader<SkippedNacosImportResource> {

    @Override
    public ConfigData load(ConfigDataLoaderContext context, SkippedNacosImportResource resource) {
        return new ConfigData(List.of());
    }
}
