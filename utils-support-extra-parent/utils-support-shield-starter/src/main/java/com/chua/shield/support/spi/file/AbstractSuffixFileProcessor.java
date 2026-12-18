package com.chua.shield.support.spi.file;

import com.chua.shield.support.spi.FileProcessContext;
import com.chua.shield.support.spi.ShieldFileProcessor;

import java.util.Set;

/**
 * 敏感资源处理器基类：命中后缀的条目整份加密（内容不做转换），具体后缀由子类声明。
 */
public abstract class AbstractSuffixFileProcessor implements ShieldFileProcessor {

    private final String name;
    private final Set<String> suffixes;

    protected AbstractSuffixFileProcessor(String name, Set<String> suffixes) {
        this.name = name;
        this.suffixes = Set.copyOf(suffixes);
    }

    @Override
    public final String name() {
        return name;
    }

    @Override
    public final Set<String> suffixes() {
        return suffixes;
    }

    @Override
    public boolean sensitive() {
        return true;
    }

    @Override
    public byte[] process(String entryName, byte[] content, FileProcessContext context) {
        return content;
    }
}
