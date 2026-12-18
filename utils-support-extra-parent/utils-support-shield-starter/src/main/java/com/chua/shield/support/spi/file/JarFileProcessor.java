package com.chua.shield.support.spi.file;

import com.chua.common.support.spi.annotations.Spi;

import java.util.Set;

/**
 * 嵌套 jar 资源处理器：jar 内以资源形式存在的 {@code .jar} 整份加密，不在明文区暴露。
 */
@Spi(value = "jar", order = 90)
public final class JarFileProcessor extends AbstractSuffixFileProcessor {

    public JarFileProcessor() {
        super("jar", Set.of(".jar"));
    }
}
