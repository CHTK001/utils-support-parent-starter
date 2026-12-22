package com.chua.common.support.task.backup;

import com.chua.common.support.collection.wrap.Wraps;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 目录备份实现
 *
 * <p>备份指定目录的所有文件，支持增量备份（仅备份变更文件）。
 *
 * @author CH
 * @since 2026/07/16
 */
@Slf4j
public class DirectoryBackup implements BackupProvider {

    /**
     * 类型
     */
    private static final String TYPE = "directory";
    /** 增量备份目录日期格式（不可变且线程安全，复用解析器实例）。 */
    private static final DateTimeFormatter BACKUP_DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    /**
     * 全量备份委托实现
     */
    private final DefaultDailyBackupProvider delegate = new DefaultDailyBackupProvider();

    /**
     * 策略类型标识：目录。
     */
    @Override
    public String type() {
        return TYPE;
    }

    /**
     * 执行全量备份（委托给 {@link DefaultDailyBackupProvider}）。
     */
    @Override
    public BackupResult execute(BackupConfig config) {
        return delegate.execute(config);
    }

    /**
     * 执行增量备份：仅拷贝修改时间晚于 最后一个backup时间 的文件。
     */
    @Override
    public BackupResult executeIncremental(BackupConfig config, long lastBackupTime) {
        long start = System.currentTimeMillis();
        try {
            Files.createDirectories(config.getBackupDir());
            String today = java.time.LocalDate.now().format(BACKUP_DATE_FORMAT);
            Path targetDir = config.getBackupDir().resolve(today);
            List<Path> changedFiles = copyChangedFiles(config.getSourceDir(), targetDir, config, lastBackupTime);

            if (changedFiles.isEmpty()) {
                return BackupResult.builder()
                        .success(true)
                        .backupPath(targetDir)
                        .fileCount(0)
                        .durationMillis(System.currentTimeMillis() - start)
                        .build();
            }

            long totalSize = changedFiles.stream()
                    .mapToLong(p -> {
                        try {
                            return Files.size(p);
                        } catch (Exception e) {
                            return 0;
                        }
                    })
                    .sum();

            return BackupResult.success(targetDir, changedFiles, totalSize, System.currentTimeMillis() - start);
        } catch (Exception e) {
            return BackupResult.failure("增量备份失败: " + e.getMessage());
        }
    }

    /**
     * 仅拷贝变更的文件
     * @param config 配置
     * @param since 自
     * @param source 源
     * @param target Target
     * @return 副本改变文件的结果
     * @throws IOException 异常
    */
    private List<Path> copyChangedFiles(Path source, Path target, BackupConfig config, long since) throws IOException {
        List<Path> changed = Wraps.list();
        if (!Files.exists(source)) {
            return changed;
        }
        Files.createDirectories(target);

        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            /**
             * 拷贝修改时间晚于增量的文件
             */
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                try {
 // 仅拷贝修改时间晚于 自 的文件
                    if (attrs.lastModifiedTime().toMillis() <= since) {
                        return FileVisitResult.CONTINUE;
                    }
                    Path dest = target.resolve(source.relativize(file));
                    Files.createDirectories(dest.getParent());
                    Files.copy(file, dest, StandardCopyOption.REPLACE_EXISTING);
                    changed.add(dest);
                } catch (IOException e) {
                    log.debug("[backup] 增量备份复制文件失败，跳过: {}", e.getMessage());
                }
                return FileVisitResult.CONTINUE;
            }
        });
        return changed;
    }
}
