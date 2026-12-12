package com.chua.common.support.config.loader;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ConfigSaveOrLoader} 门户测试：file/local 文件载体的真实落盘往返。
 *
 * <p>门户入口 = SPI 按名取 {@code file}/{@code local} 实现；落盘根经
 * {@code ConfigSaveLoadSetting.rootPath} 指向临时目录（SPI 无参实例的默认根是
 * {@code {user.home}/.config}，测试不污染用户目录）。断言落在业务结论上：
 * 注册表、未知名回落 {@code @SpiDefault} 文件实现、缺失时读为空、保存后文件
 * 真实存在且读回逐字节一致、删除后不存在、越界键三路拒绝（save 回失败结果、
 * load/delete 抛 {@code IllegalArgumentException}）。</p>
 */
class FileConfigSaveOrLoaderTest {

    @Test
    void fileAndLocalAreRegisteredAndUnknownFallsBack() {
        Set<String> names = ServiceProvider.of(ConfigSaveOrLoader.class).getExtensions();
        assertTrue(names.contains("FILE"), "注册表必须含 FILE，实际 " + names);
        assertTrue(names.contains("LOCAL"), "注册表必须含 LOCAL，实际 " + names);
        ConfigSaveOrLoader file = ServiceProvider.of(ConfigSaveOrLoader.class).getExtension("file");
        ConfigSaveOrLoader local = ServiceProvider.of(ConfigSaveOrLoader.class).getExtension("local");
        // @SpiDefault：未知名不返回 null，回落文件默认实现（探针实测口径）
        ConfigSaveOrLoader unknown = ServiceProvider.of(ConfigSaveOrLoader.class).getExtension("no-such-backend");
        assertNotNull(file);
        assertNotNull(local);
        assertEquals(FileConfigSaveOrLoader.class, file.getClass());
        assertEquals(FileConfigSaveOrLoader.class, local.getClass());
        assertEquals(FileConfigSaveOrLoader.class, unknown.getClass(),
                "未知后端必须回落 @SpiDefault 文件实现");
        assertEquals(StandardCharsets.UTF_8, file.charset());
    }

    @Test
    void saveLoadDeleteRoundTripsInTempRoot(@TempDir Path root) throws Exception {
        ConfigSaveLoadSetting setting = ConfigSaveLoadSetting.builder()
                .rootPath(root.toString())
                .build();
        ConfigSaveOrLoader loader = new FileConfigSaveOrLoader(setting);

        assertTrue(loader.loadBytes("missing.txt").isEmpty(), "缺失键必须读为空");

        byte[] content = "hello-config".getBytes(StandardCharsets.UTF_8);
        ConfigSaveResult saved = loader.saveBytes("sub/k.txt", content);
        assertTrue(saved.isSuccess(), "保存必须成功，msg=" + saved.getMessage());
        assertEquals(12, saved.getSize());
        assertTrue(saved.getLocation().replace('\\', '/').endsWith("sub/k.txt"),
                "落盘位置必须在临时根下，实际 " + saved.getLocation());
        assertTrue(Files.exists(root.resolve("sub/k.txt")), "文件必须真实落盘");

        Optional<byte[]> loaded = loader.loadBytes("sub/k.txt");
        assertTrue(loaded.isPresent());
        assertArrayEquals(content, loaded.get(), "读回内容必须逐字节一致");

        assertTrue(loader.delete("sub/k.txt"), "删除必须成功");
        assertFalse(Files.exists(root.resolve("sub/k.txt")), "删除后文件必须不存在");
        assertTrue(loader.loadBytes("sub/k.txt").isEmpty(), "删除后必须读为空");
    }

    @Test
    void escapingKeyIsRejectedOnAllPaths(@TempDir Path root) {
        ConfigSaveLoadSetting setting = ConfigSaveLoadSetting.builder()
                .rootPath(root.toString())
                .build();
        ConfigSaveOrLoader loader = new FileConfigSaveOrLoader(setting);
        String evil = "../evil.txt";

        ConfigSaveResult saved = loader.saveBytes(evil, "x".getBytes(StandardCharsets.UTF_8));
        assertFalse(saved.isSuccess(), "越界键保存必须回失败结果，不得静默落盘");
        assertTrue(saved.getMessage().contains("escapes root path"),
                "失败原因必须可读，实际 " + saved.getMessage());
        assertThrows(IllegalArgumentException.class, () -> loader.loadBytes(evil),
                "越界键读取必须抛 IllegalArgumentException");
        assertThrows(IllegalArgumentException.class, () -> loader.delete(evil),
                "越界键删除必须抛 IllegalArgumentException");
        assertFalse(Files.exists(root.getParent().resolve("evil.txt")),
                "越界文件不得写到根目录之外");
    }
}
