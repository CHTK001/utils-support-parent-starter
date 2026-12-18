package com.chua.shield.support.spi.file;

import com.chua.common.support.spi.annotations.Spi;

import java.util.Set;

/**
 * 文本/模板/SQL 资源处理器。
 */
@Spi(value = "text", order = 90)
public final class TextFileProcessor extends AbstractSuffixFileProcessor {

    public TextFileProcessor() {
        super("text", Set.of(".txt", ".ftl", ".vm", ".sql", ".toml", ".conf", ".ini"));
    }
}
