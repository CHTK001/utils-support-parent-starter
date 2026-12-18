package com.chua.shield.support.spi.file;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.shield.support.pack.ClassShieldTransformer;
import com.chua.shield.support.spi.FileProcessContext;
import com.chua.shield.support.spi.ShieldFileProcessor;

import java.util.Locale;
import java.util.Set;

/**
 * Java 文件处理器：{@code .class} 走 ASM 改写（字符串常量加密 + 入口空指令填充），
 * {@code .java} 源码不参与字节码改写，但同样视为敏感资源整份加密。
 */
@Spi(value = "java", order = 100)
public final class JavaFileProcessor implements ShieldFileProcessor {

    private static final Set<String> SUFFIXES = Set.of(".class", ".java");

    @Override
    public String name() {
        return "java";
    }

    @Override
    public Set<String> suffixes() {
        return SUFFIXES;
    }

    @Override
    public boolean sensitive() {
        return true;
    }

    @Override
    public byte[] process(String entryName, byte[] content, FileProcessContext context) {
        if (!entryName.toLowerCase(Locale.ROOT).endsWith(".class")) {
            return content;
        }
        return ClassShieldTransformer.transform(content, context.stringKey(),
                context.obscureStrings(), context.padding());
    }
}
