package com.chua.common.support.task.backup;

import com.chua.common.support.spi.ServiceProvider;
import lombok.extern.slf4j.Slf4j;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

/**
 * 备份管理器
 *
 * <p>提供统一的备份操作入口，支持通过 SPI 自动发现备份策略实现。
 *
 * <h3>使用示例</h3>
 * <pre>{@code
 *   // 使用默认策略
 *   BackupManager manager = new BackupManager();
 *   BackupResult result = manager.backup(config);
 *
 *   // 使用指定策略
 *   BackupResult result = manager.backup(config, "daily");
 *
 *   // 使用目录备份
 *   BackupResult result = manager.backupDirectory(config);
 *
 *   // 使用轮询目录备份
 *   BackupResult result = manager.backupPolledDirectory(config);
 * }</pre>*   // 使用轮询目录备份
 *   BackupResult result = manager.backupPolledDirectory(config);
 * }
 *
 * @author CH
 * @since 2026/07/16
 */
@Slf4j
public class BackupManager {

    /**
     * 数据库/表备份调度器（原生优先、JDBC 兜底）。
     */
    private final DatabaseBackupDispatcher databaseDispatcher = new DatabaseBackupDispatcher();

    /**
     * 使用默认策略（daily）执行备份
     *
     * @param config 备份配置
     * @return 备份结果
     */
    public BackupResult backup(BackupConfig config) {
        return backup(config, "daily");
    }

    /**
     * 使用指定策略执行备份
     *
     * <p>通过 SPI 查找策略实现，未找到则使用默认 daily 策略。
     *
     * @param config       备份配置
     * @param strategyType 策略类型标识
     * @return 备份结果
     */
    public BackupResult backup(BackupConfig config, String strategyType) {
        BackupProvider strategy = findProvider(strategyType);
        return strategy.execute(config);
    }

    /**
     * 执行增量备份
     *
     * @param config         备份配置
     * @param lastBackupTime 上次备份时间戳
     * @return 备份结果
     */
    public BackupResult backupIncremental(BackupConfig config, long lastBackupTime) {
        BackupProvider strategy = findProvider("directory");
        return strategy.executeIncremental(config, lastBackupTime);
    }

    /**
     * 执行目录备份
     *
     * @param config 备份配置
     * @return 备份结果
     */
    public BackupResult backupDirectory(BackupConfig config) {
        return backup(config, "directory");
    }

    /**
     * 执行轮询目录备份
     *
     * @param config 备份配置
     * @return 备份结果
     */
    public BackupResult backupPolledDirectory(BackupConfig config) {
        return backup(config, "polled");
    }

    /**
     * 执行轮询目录备份（自定义转换器）
     *
     * @param config      备份配置
     * @param transformer 记录转换器
     * @return 备份结果
     */
    public BackupResult backupPolledDirectory(BackupConfig config,
                                              PolledDirectoryBackup.RecordTransformer transformer) {
        var strategy = new PolledDirectoryBackup(transformer);
        return strategy.execute(config);
    }

    /**
     * 执行数据库级备份。
     *
     * <p>调度器按 JDBC URL 选择数据库族原生实现（mysqldump / pg_dump / 文件快照等）；
     * 原生工具缺失或执行失败时自动回落 JDBC 逻辑导出。结果通过 mode/fallback 标记实际路径。
     *
     * @param config 数据库备份配置
     * @return 备份结果
     */
    public BackupResult backupDatabase(DatabaseBackupConfig config) {
        return databaseDispatcher.backupDatabase(config);
    }

    /**
     * 执行表级备份。
     *
     * <p>原生工具支持表清单时优先使用原生命令，否则回落 JDBC 表级导出。
     *
     * @param config 表备份配置
     * @return 备份结果
     */
    public BackupResult backupTables(TableBackupConfig config) {
        return databaseDispatcher.backupTables(config);
    }

    /**
     * 读取数据库表清单（与备份同一套 include/exclude 规则）。
     *
     * @param config 数据库备份配置
     * @return 表名列表
     */
    public List<String> listTables(DatabaseBackupConfig config) {
        return databaseDispatcher.listTables(config);
    }

    /**
     * 恢复数据库备份（当前统一走 JDBC 恢复；原生恢复失败不自动重放）。
     *
     * @param config 数据库恢复配置
     * @return 恢复结果
     */
    public DatabaseRestoreResult restoreDatabase(DatabaseRestoreConfig config) {
        return databaseDispatcher.restoreDatabase(config);
    }

    // ==================== 预检 / 校验 / 历史 ====================

    /**
     * 恢复前只读预检：脚本可读、备份清单（含可选 SHA-256 校验和）、目标库连通性、
     * 空库检查、语句解析计数；不对目标库执行任何写操作。
     *
     * @param config 数据库恢复配置
     * @return 预检结果
     */
    public RestorePreflight.PreflightResult preflightRestore(DatabaseRestoreConfig config) {
        return RestorePreflight.check(config);
    }

    /**
     * 恢复试运行：在单连接事务内执行全部脚本后回滚，验证语句真实可执行。
     * 注意 MySQL DDL 隐式提交无法回滚，请勿对生产库执行。
     *
     * @param config 数据库恢复配置
     * @return 预检结果
     */
    public RestorePreflight.PreflightResult dryRunRestore(DatabaseRestoreConfig config) {
        return RestorePreflight.dryRun(config);
    }

    /**
     * 离线校验备份产物完整性：按备份清单逐文件核对字节数与 SHA-256（支持目录/.sql/.zip）。
     *
     * @param target 备份目录、.sql 脚本或 .zip 归档
     * @return 校验结果
     */
    public BackupVerifier.VerificationResult verifyBackup(Path target) {
        return BackupVerifier.verify(target);
    }

    /**
     * 查询最近的数据库备份历史。
     *
     * @param store 备份历史存储（如内置 {@link JsonlBackupHistoryStore}）
     * @param limit 最多返回条数
     * @return 历史记录列表（按开始时间倒序）
     */
    public List<BackupHistoryRecord> history(BackupHistoryStore store, int limit) {
        return store.list(limit);
    }

    /**
     * 清理过期备份
     *
     * @param config 备份配置
     * @return 清理的文件数
     */
    public int cleanExpired(BackupConfig config) {
        return findProvider("daily").cleanExpired(config);
    }

    /**
     * 获取备份列表
     *
     * @param config 备份配置
     * @return 备份文件列表
     */
    public List<Path> listBackups(BackupConfig config) {
        return findProvider("daily").listBackups(config);
    }

    // ==================== 恢复操作 ====================

    /**
     * Restore
     */
    private final BackupRestore restore = new DefaultBackupRestore();

    /**
     * 恢复备份（按配置中的日期）
     *
     * @param config 恢复配置
     * @return 恢复结果
     */
    public RestoreResult restore(RestoreConfig config) {
        return restore.restore(config);
    }

    /**
     * 恢复最新备份
     *
     * @param config 恢复配置
     * @return 恢复结果
     */
    public RestoreResult restoreLatest(RestoreConfig config) {
        return restore.restoreLatest(config);
    }

    /**
     * 按日期恢复
     *
     * @param config 恢复配置
     * @param date   恢复日期
     * @return 恢复结果
     */
    public RestoreResult restoreByDate(RestoreConfig config, LocalDate date) {
        return restore.restoreByDate(config, date);
    }

    /**
     * 获取可恢复的备份日期列表
     *
     * @param backupDir 备份根目录
     * @return 日期列表（降序）
     */
    public List<LocalDate> listAvailableDates(Path backupDir) {
        return restore.listAvailableDates(backupDir);
    }

    /**
     * 通过 SPI 查找策略实现
     * @param type 类型
     * @return findProvider的结果
     */
    private BackupProvider findProvider(String type) {
        try {
            BackupProvider strategy = ServiceProvider.of(BackupProvider.class)
                    .getExtension(type);
            if (strategy != null) {
                return strategy;
            }
        } catch (Exception e) {
            log.debug("[backup] SPI 策略加载失败，回退内置实现: {}", e.getMessage());
        }
        // 回退到内置实现
        return switch (type) {
            case "directory" -> new DirectoryBackup();
            case "polled" -> new PolledDirectoryBackup();
            default -> new DefaultDailyBackupProvider();
        };
    }
}
