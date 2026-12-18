package com.chua.shield.support.spi.file;

import com.chua.common.support.spi.annotations.Spi;

import java.util.Set;

/**
 * YAML 配置处理器：{@code .yml}/{@code .yaml} 整份加密，jar 内不留明文配置。
 */
@Spi(value = "yaml", order = 90)
public final class YamlFileProcessor extends AbstractSuffixFileProcessor {

    public YamlFileProcessor() {
        super("yaml", Set.of(".yml", ".yaml"));
    }
}
