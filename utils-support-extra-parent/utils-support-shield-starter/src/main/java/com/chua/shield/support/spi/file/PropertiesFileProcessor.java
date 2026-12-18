package com.chua.shield.support.spi.file;

import com.chua.common.support.spi.annotations.Spi;

import java.util.Set;

/**
 * properties 配置处理器。
 */
@Spi(value = "properties", order = 90)
public final class PropertiesFileProcessor extends AbstractSuffixFileProcessor {

    public PropertiesFileProcessor() {
        super("properties", Set.of(".properties"));
    }
}
