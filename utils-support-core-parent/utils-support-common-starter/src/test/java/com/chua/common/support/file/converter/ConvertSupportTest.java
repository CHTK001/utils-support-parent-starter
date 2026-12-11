package com.chua.common.support.file.converter;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FileConvertSystem} 路由门户测试：{@link ConvertSupport}。
 *
 * <p>ConvertSupport 是调用方真正使用的入口：按「源格式 -> 目标格式」遍历 SPI 实现，
 * 命中第一个 {@code isSupported} 的实现后执行转换；没有实现命中时必须显式抛错，
 * 不能静默成功或返回半成品。</p>
 *
 * <p>本模块（common-starter）自身不带任何 FileConvertSystem 实现，因此这里覆盖的
 * 「无匹配转换器」路径是确定的。真实转换链路需要对应外部工具，未在本用例内验证。</p>
 */
class ConvertSupportTest {

    @Test
    void builderIsConstructibleForAnyPair() {
        assertNotNull(ConvertSupport.convert("docx", "pdf"), "转换入口必须总能构造");
        assertNotNull(ConvertSupport.convert("不存在的源", "不存在的目标"));
    }

    @Test
    void unmatchedConversionFailsLoudly() {
        UnsupportedOperationException failure = assertThrows(UnsupportedOperationException.class,
                () -> ConvertSupport.convert("docx", "pdf").convert());
        assertNotNull(failure.getMessage());
        assertTrue(failure.getMessage().contains("docx -> pdf"),
                "报错必须带上未命中的转换对，实际 " + failure.getMessage());
    }

    @Test
    void cliHasNoConverterRegisteredInThisModule() {
        // 断言前提：common-starter 不携带实现，所以路由必然落空（防止以后误加实现让用例变成假绿）
        assertTrue(ServiceProvider.of(FileConvertSystem.class).getExtensions().isEmpty(),
                "common-starter 不应注册任何 FileConvertSystem 实现");
    }
}
