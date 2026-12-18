package com.chua.shield.support.spi.file;

import com.chua.common.support.spi.annotations.Spi;

import java.util.Set;

/**
 * JSON 资源处理器。
 */
@Spi(value = "json", order = 90)
public final class JsonFileProcessor extends AbstractSuffixFileProcessor {

    public JsonFileProcessor() {
        super("json", Set.of(".json"));
    }
}
