package com.chua.common.support.config.loader;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.spi.annotations.SpiDefault;
import com.chua.common.support.spi.annotations.SpiOrder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Optional;

/**
 * 本地文件系统实现的配置保存/加载器。
 *
 * <p>将配置数据以文件形式存储在本地磁盘上。默认根路径为 ${user.home}/.config。
 * 支持原子写入（先写临时文件再移动），确保写入操作的完整性。
 * 具有路径逃逸检查，防止 key 中包含 ../ 等路径穿越攻击。</p>
 *
 * <p>本实现是 {@link ConfigSaveOrLoader} 的<b>默认实现</b>（{@code @SpiDefault}）：
 * 未显式选择存储后端（{@code getExtension} 未命中 / {@code getPriority} 无更高优先级
 * 实现）时一律回落到本地文件，调用方无需判空。</p>
 *
 * @author CH
 * @since 2024/12/20
 * @see ConfigSaveOrLoader
 */
@SpiDefault
@Spi({"file", "local"})
@SpiOrder(100)
public class FileConfigSaveOrLoader extends AbstractConfigSaveOrLoader {

    /**
     * 配置根路径
     */
    private final Path rootPath;

    /**
     * 创建 FileConfigSaveOrLoader 实例
     */
    public FileConfigSaveOrLoader() {
        this(ConfigSaveLoadSetting.builder().build());
    }

    /**
     * 创建 FileConfigSaveOrLoader 实例
     * @param setting setting
     */
    public FileConfigSaveOrLoader(ConfigSaveLoadSetting setting) {
        super(setting);
        this.rootPath = Paths.get(this.setting.getRootPath()).toAbsolutePath().normalize();
    }

    /**
     * 保存Bytes
     */
    @Override
    public ConfigSaveResult saveBytes(String key, byte[] content) {
        String normalizedKey = normalizeKey(key);
        byte[] bytes = content == null ? new byte[0] : content;
        try {
            Path target = resolve(normalizedKey);
            Path parent = target.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path temp = target.resolveSibling(target.getFileName() + ".tmp." + System.nanoTime());
            Files.write(temp, bytes);
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException ignored) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return success(normalizedKey, target.toString(), bytes.length);
        } catch (Exception e) {
            return failure(normalizedKey, e.getMessage());
        }
    }

    /**
     * 加载Bytes
     */
    @Override
    public Optional<byte[]> loadBytes(String key) {
        String normalizedKey = normalizeKey(key);
        try {
            Path target = resolve(normalizedKey);
            if (!Files.exists(target) || Files.isDirectory(target)) {
                return Optional.empty();
            }
            return Optional.of(Files.readAllBytes(target));
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load config: " + normalizedKey, e);
        }
    }

    /**
     * 删除
     */
    @Override
    public boolean delete(String key) {
        String normalizedKey = normalizeKey(key);
        try {
            return Files.deleteIfExists(resolve(normalizedKey));
        } catch (IOException e) {
            throw new IllegalStateException("Failed to delete config: " + normalizedKey, e);
        }
    }

    /**
     * 解析
     * @param key 键，不允许为 null
     * @return 路径 对象
     */
    private Path resolve(String key) {
        Path target = rootPath.resolve(key).normalize();
        if (!target.startsWith(rootPath)) {
            throw new IllegalArgumentException("config key escapes root path: " + key);
        }
        return target;
    }
}
