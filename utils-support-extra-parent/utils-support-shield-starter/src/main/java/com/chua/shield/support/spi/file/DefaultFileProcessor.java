package com.chua.shield.support.spi.file;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.shield.support.spi.FileProcessContext;
import com.chua.shield.support.spi.ShieldFileProcessor;

import java.util.Collections;
import java.util.Set;

/**
 * 未命中后缀的兜底处理器：不转换、不强制加密，是否加密由打包选项的 {@code encryptSuffixes} 决定。
 */
@Spi(value = "default", order = -100)
public final class DefaultFileProcessor implements ShieldFileProcessor {

    public static final DefaultFileProcessor INSTANCE = new DefaultFileProcessor();

    public DefaultFileProcessor() {
    }

    @Override
    public String name() {
        return "default";
    }

    @Override
    public Set<String> suffixes() {
        return Collections.emptySet();
    }

    @Override
    public boolean sensitive() {
        return false;
    }

    @Override
    public byte[] process(String entryName, byte[] content, FileProcessContext context) {
        return content;
    }
}
