package com.chua.common.support.task.backup;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 单批次备份归档解析。校验、预检和正式恢复共用同一接受规则。
 *
 * <p>拒绝不安全路径、重名脚本与多份清单，不猜测多批次归档的恢复顺序。
 */
final class BackupArchive {
    private BackupArchive() {
    }

    /**
     * 解包到调用方拥有的临时目录；调用方必须在所有退出路径清理目录。
     *
     * @param archive ZIP 归档
     * @param directory 临时目录
     * @return 按文件名排序的 SQL 脚本
     * @throws IOException 归档无效或文件操作失败
     */
    static List<Path> extract(Path archive, Path directory) throws IOException {
        List<Path> scripts = new ArrayList<>();
        Set<String> names = new HashSet<>();
        String batchParent = null;
        try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(archive), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName().replace('\\', '/');
                if (name.startsWith("/") || name.contains(":")
                        || List.of(name.split("/")).contains("..")) {
                    throw new IOException("ZIP 包含不安全路径: " + name);
                }
                if (entry.isDirectory()) {
                    continue;
                }
                int slash = name.lastIndexOf('/');
                String base = name.substring(slash + 1);
                boolean manifest = BackupManifest.MANIFEST_FILE_NAME.equals(base);
                if (!manifest && !base.toLowerCase(Locale.ROOT).endsWith(".sql")) {
                    continue;
                }
                String parent = name.substring(0, slash + 1);
                if (batchParent != null && !batchParent.equals(parent)) {
                    throw new IOException("ZIP 包含多个批次目录，请选择单批次归档");
                }
                batchParent = parent;
                if (!names.add(base.toLowerCase(Locale.ROOT))) {
                    throw new IOException("ZIP 包含重复脚本或清单: " + base);
                }
                Path target = directory.resolve(base);
                Files.copy(zip, target);
                if (!manifest) {
                    scripts.add(target);
                }
            }
        }
        if (scripts.isEmpty()) {
            throw new IOException("ZIP 归档中未找到 .sql 脚本");
        }
        scripts.sort(Comparator.comparing(path -> path.getFileName().toString()));
        return List.copyOf(scripts);
    }
}
