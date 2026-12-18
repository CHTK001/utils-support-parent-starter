package com.chua.shield.support.spi.file;

import com.chua.common.support.spi.annotations.Spi;

import java.util.Set;

/**
 * XML 资源处理器。
 */
@Spi(value = "xml", order = 90)
public final class XmlFileProcessor extends AbstractSuffixFileProcessor {

    public XmlFileProcessor() {
        super("xml", Set.of(".xml"));
    }
}
