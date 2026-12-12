package com.chua.common.support.lang.cmd;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link CliTool} 门户测试：三工具经 SPI 按名取用与定位口径。
 *
 * <p>门户入口 = {@code ServiceProvider.of(CliTool.class).getExtension(name)}。
 * 断言落在业务结论上：注册表含三名、未知实现回 {@code null}、每个工具的
 * name 与登记名一致、定位结果满足「可用 ≡ locate 有值」（本机实测 tshark /
 * nvidia-smi 已装、aria2c 未装，两条分支都真实走过）；未装工具的版本必须回
 * {@code unknown} 而不是抛异常。版本字符串随本机安装版本变化，不硬编码。</p>
 */
class CliToolTest {

    @Test
    void builtinToolsAreRegistered() {
        Set<String> names = ServiceProvider.of(CliTool.class).getExtensions();
        for (String name : new String[]{"TSHARK", "ARIA2C", "NVIDIA-SMI", "NMAP"}) {
            assertTrue(names.contains(name), "注册表必须含 " + name + "，实际 " + names);
        }
        assertEquals("tshark", ServiceProvider.of(CliTool.class).getExtension("tshark").name());
        assertEquals("aria2c", ServiceProvider.of(CliTool.class).getExtension("aria2c").name());
        assertEquals("nvidia-smi", ServiceProvider.of(CliTool.class).getExtension("nvidia-smi").name());
        assertNull(ServiceProvider.of(CliTool.class).getExtension("no-such-tool"),
                "未知实现必须返回 null");
    }

    @Test
    void locateAndAvailabilityAgree() {
        for (String name : new String[]{"tshark", "aria2c", "nvidia-smi"}) {
            CliTool tool = ServiceProvider.of(CliTool.class).getExtension(name);
            assertNotNull(tool, name + " 必须能 SPI 取到实现");
            boolean located = tool.locate().isPresent();
            assertEquals(located, tool.isAvailable(),
                    name + " 必须满足可用 ≡ 定位有值（无 minVersion 额外门槛时）");
            if (located) {
                assertTrue(Files.exists(tool.locate().get()),
                        name + " 定位到的可执行文件必须真实存在");
            }
        }
    }

    @Test
    void missingToolVersionIsUnknownNotException() {
        CliTool aria2c = ServiceProvider.of(CliTool.class).getExtension("aria2c");
        assertNotNull(aria2c);
        if (!aria2c.locate().isPresent()) {
            assertEquals(CliVersion.unknown(), aria2c.version(),
                    "未安装工具的版本必须回 unknown");
            assertFalse(aria2c.isAvailable());
        }
    }
}
