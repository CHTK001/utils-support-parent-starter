package com.chua.ibd.support.converter;

import com.chua.common.support.file.converter.FileConvertSystem;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FileConvertSystem} 门户测试：InnoDB .ibd 转 SQL。
 *
 * <p>真实转换需要一份 .ibd 文件，本用例只验证路由判定。</p>
 */
class IbdToSqlFileConvertSystemTest {

    @Test
    void spiDiscoveryExposesIbdConverter() {
        ServiceProvider<FileConvertSystem> provider = ServiceProvider.of(FileConvertSystem.class);
        assertTrue(provider.getExtensions().contains("IBD2SQL"),
                "SPI 必须暴露 IBD2SQL，实际 " + provider.getExtensions());
        FileConvertSystem converter = provider.getExtension("ibd2sql");
        assertNotNull(converter);
        assertEquals(IbdToSqlFileConvertSystem.class, converter.getClass());
    }

    @Test
    void onlyIbdToSqlIsSupported() {
        FileConvertSystem converter = ServiceProvider.of(FileConvertSystem.class).getExtension("ibd2sql");
        assertNotNull(converter);
        assertTrue(converter.isSupported("ibd", "sql"));
        assertFalse(converter.isSupported("ibd", "json"), "ibd 只能转 sql");
        assertFalse(converter.isSupported("mysql", "sql"), "非 ibd 源必须拒绝");
        assertFalse(converter.isSupported("ibd", "html"));
    }
}
