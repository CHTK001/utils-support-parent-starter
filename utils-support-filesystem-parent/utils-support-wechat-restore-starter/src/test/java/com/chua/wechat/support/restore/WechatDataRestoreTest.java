package com.chua.wechat.support.restore;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.task.restore.DataRestore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 微信还原器门户测试（{@link DataRestore} 契约下 wechat 实现）：注册与非法源拒绝。
 *
 * <p>门户入口 = 静态 {@code DataRestore.create("wechat")}（内部走 SPI）。
 * 真实还原需本机微信数据库文件（C 级，本机无样本），本类只断言离线可证
 * 结论：注册表、{@code type()}、不存在的源路径显式拒绝。真实数据库还原标未实测。</p>
 */
class WechatDataRestoreTest {

    @Test
    void wechatRestoreIsRegistered() {
        Set<String> names = ServiceProvider.of(DataRestore.class).getExtensions();
        assertTrue(names.contains("WECHAT"), "注册表必须含 WECHAT，实际 " + names);
        DataRestore restore = DataRestore.create("wechat");
        assertNotNull(restore);
        assertEquals(WechatDataRestore.class, restore.getClass());
        assertEquals("wechat", restore.type());
    }

    @Test
    void missingSourceIsRejected(@TempDir Path dir) {
        DataRestore restore = DataRestore.create("wechat");
        assertThrows(IllegalArgumentException.class,
                () -> restore.restore(dir.resolve("no-such-source.bin").toFile()),
                "不存在的源路径必须显式拒绝，不得伪造还原结果");
    }
}
