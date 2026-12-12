package com.chua.ibd.support.restore;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.task.restore.DataRestore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * IBD 还原器门户测试（{@link DataRestore} 契约下 ibd 实现）：注册与非法源拒绝。
 *
 * <p>门户入口 = 静态 {@code DataRestore.create("ibd")}（内部走 SPI）。
 * 真实还原需 MySQL IBD 表空间文件（C 级，本机无样本），本类只断言离线
 * 可证结论：注册表、{@code type()}、未知类型经 {@code create} 抛
 * {@code IllegalArgumentException}、不存在的源文件显式拒绝。真实文件还原标未实测。</p>
 *
 * <p>本类挂在 ibd-starter：全仓 {@code DataRestore} 门户只有一个实现类
 * 覆盖 ibd 一侧，wechat 一侧在 wechat-restore-starter 的同名门户类覆盖。</p>
 */
class IbdDataRestoreTest {

    @Test
    void ibdRestoreIsRegistered() {
        Set<String> names = ServiceProvider.of(DataRestore.class).getExtensions();
        assertTrue(names.contains("IBD"), "注册表必须含 IBD，实际 " + names);
        DataRestore restore = DataRestore.create("ibd");
        assertNotNull(restore);
        assertEquals(IbdDataRestore.class, restore.getClass());
        assertEquals("ibd", restore.type());
    }

    @Test
    void unknownRestoreTypeIsRejected() {
        IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class,
                () -> DataRestore.create("no-such-restore-type"),
                "未知还原类型必须显式拒绝（契约 create 口径）");
        assertTrue(thrown.getMessage().contains("no-such-restore-type"),
                "失败信息必须点名未知类型，实际 " + thrown.getMessage());
    }

    @Test
    void missingSourceIsRejected(@TempDir Path dir) {
        DataRestore restore = DataRestore.create("ibd");
        assertThrows(IllegalArgumentException.class,
                () -> restore.restore(dir.resolve("no-such-source.bin").toFile()),
                "不存在的源文件必须显式拒绝，不得伪造还原结果");
    }

    @Test
    void garbageSourceFailsExplicitly(@TempDir Path dir) throws Exception {
        DataRestore restore = DataRestore.create("ibd");
        Path garbage = dir.resolve("garbage.ibd");
        Files.write(garbage, new byte[]{1, 2, 3, 4, 5, 6, 7, 8});
        // 真实口径（探针实测）：不抛异常，回 success=false 结果且不产出文件
        com.chua.common.support.task.restore.DataRestoreResult result = restore.restore(garbage.toFile());
        assertFalse(result.isSuccess(), "非法 IBD 必须回失败结果，不得谎报还原成功");
        assertTrue(result.getOutputFiles().isEmpty(), "失败时不得产出输出文件");
        assertNotNull(result.getErrorMessage(), "失败原因必须可读");
    }
}
