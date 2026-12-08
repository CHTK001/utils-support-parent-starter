package com.chua.common.support.task.backup;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 备份完整性校验器，逐文件流式核对字节数与 SHA-256。
 *
 * <p>支持单个 SQL、批次目录及单批次 ZIP。未收录的脚本属于校验错误，
 * 不把无法强校验恢复的归档标为完整。
 */
public final class BackupVerifier {
    private BackupVerifier() {
    }

    /**
     * 校验备份产物，不连接数据库。
     *
     * @param target SQL、目录或 ZIP
     * @return 完整性校验结果
     */
    public static VerificationResult verify(Path target) {
        Path temporary = null;
        try {
            if (target == null || !Files.exists(target)) {
                return VerificationResult.fail("校验目标不存在: " + target);
            }
            Path absolute = target.toAbsolutePath().normalize();
            if (Files.isSymbolicLink(absolute)) {
                return VerificationResult.fail("校验目标不能是符号链接: " + target);
            }
            if (Files.isDirectory(absolute)) {
                return verifyDirectory(absolute);
            }
            String name = absolute.getFileName().toString().toLowerCase(Locale.ROOT);
            if (name.endsWith(".zip")) {
                temporary = Files.createTempDirectory("db-verify-");
                BackupArchive.extract(absolute, temporary);
                return verifyDirectory(temporary);
            }
            if (name.endsWith(".sql")) {
                BackupManifest manifest = readManifest(absolute.getParent());
                BackupManifest.FileEntry entry = manifest.entryFor(absolute.getFileName().toString());
                if (entry == null) {
                    return VerificationResult.fail("备份清单缺少文件条目: " + absolute.getFileName());
                }
                List<String> errors = new ArrayList<>();
                verifyEntry(absolute.getParent(), entry, errors);
                return new VerificationResult(errors.isEmpty(), 1, errors, List.of());
            }
            return VerificationResult.fail("不支持的校验目标: " + target);
        } catch (Exception e) {
            return VerificationResult.fail("校验失败: " + e.getMessage());
        } finally {
            if (temporary != null) {
                JdbcDatabaseBackupProvider.deleteDirectory(temporary);
            }
        }
    }

    private static BackupManifest readManifest(Path directory) throws IOException {
        Path file = directory.resolve(BackupManifest.MANIFEST_FILE_NAME);
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("未找到安全的备份清单: " + file);
        }
        return BackupManifest.fromJson(Files.readString(file, StandardCharsets.UTF_8));
    }

    private static VerificationResult verifyDirectory(Path directory) throws IOException {
        List<String> errors = new ArrayList<>();
        int checked = 0;
        if (!Files.exists(directory.resolve(BackupManifest.MANIFEST_FILE_NAME))) {
            try (var children = Files.list(directory)) {
                for (Path child : children.toList()) {
                    if (Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)) {
                        VerificationResult part = verifyDirectory(child);
                        checked += part.filesChecked();
                        errors.addAll(part.errors());
                    } else if (child.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".sql")) {
                        errors.add("未收录的脚本: " + child);
                    }
                }
            }
            if (checked == 0) {
                errors.add("未找到可校验的备份清单: " + directory);
            }
        } else {
            BackupManifest manifest = readManifest(directory);
            Set<String> declared = new HashSet<>();
            for (BackupManifest.FileEntry entry : manifest.files()) {
                declared.add(entry.fileName());
                verifyEntry(directory, entry, errors);
                checked++;
            }
            try (var children = Files.list(directory)) {
                for (Path child : children.toList()) {
                    String name = child.getFileName().toString();
                    if (name.toLowerCase(Locale.ROOT).endsWith(".sql") && !declared.contains(name)) {
                        errors.add("未收录的脚本: " + name);
                    }
                }
            }
        }
        return new VerificationResult(errors.isEmpty(), checked, errors, List.of());
    }

    private static void verifyEntry(Path directory, BackupManifest.FileEntry entry, List<String> errors)
            throws IOException {
        Path file = directory.resolve(entry.fileName());
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            errors.add("文件缺失或不是常规文件: " + entry.fileName());
            return;
        }
        if (Files.size(file) != entry.sizeBytes()) {
            errors.add("字节数不匹配: " + entry.fileName());
        }
        if (!BackupManifest.sha256Hex(file).equalsIgnoreCase(entry.sha256())) {
            errors.add("SHA-256 不匹配: " + entry.fileName());
        }
    }

    /**
     * 校验结果，错误使 success 为 false；列表不可变。
     *
     * @param success 是否完整
     * @param filesChecked 已核对文件数
     * @param errors 错误
     * @param warnings 非失败提示
     */
    public record VerificationResult(boolean success, int filesChecked, List<String> errors, List<String> warnings) {
        public VerificationResult {
            errors = errors == null ? List.of() : List.copyOf(errors);
            warnings = warnings == null ? List.of() : List.copyOf(warnings);
        }

        static VerificationResult fail(String error) {
            return new VerificationResult(false, 0, List.of(error), List.of());
        }
    }
}
