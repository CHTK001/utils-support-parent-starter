/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  com.chua.common.support.spi.ServiceProvider
 *  lombok.Generated
 *  org.slf4j.Logger
 *  org.slf4j.LoggerFactory
 */
package com.chua.common.support.task.backup;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.task.backup.BackupResult;
import com.chua.common.support.task.backup.DatabaseBackupConfig;
import com.chua.common.support.task.backup.DatabaseBackupProvider;
import com.chua.common.support.task.backup.DatabaseRestoreConfig;
import com.chua.common.support.task.backup.DatabaseRestoreResult;
import com.chua.common.support.task.backup.JdbcDatabaseBackupProvider;
import com.chua.common.support.task.backup.TableBackupConfig;
import com.chua.common.support.task.backup.TableBackupProvider;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import lombok.Generated;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class DatabaseBackupDispatcher {
    @Generated
    private static final Logger log = LoggerFactory.getLogger(DatabaseBackupDispatcher.class);
    private static final int NATIVE_ORDER = 100;

    public BackupResult backupDatabase(DatabaseBackupConfig config) {
        DatabaseBackupProvider nativeProvider;
        String mode = DatabaseBackupDispatcher.normalizeMode(config.getBackupMode());
        JdbcDatabaseBackupProvider jdbc = DatabaseBackupDispatcher.jdbcProvider();
        if (!"jdbc".equals(mode) && (nativeProvider = this.findDatabaseProvider(config)) != null) {
            try {
                BackupResult result = nativeProvider.backup(config);
                if (result != null && result.isSuccess()) {
                    if (result.getMode() == null) {
                        result.setMode(nativeProvider.name());
                    }
                    return result;
                }
                log.warn("[backup] 原生数据库备份未成功，回落 JDBC: {} ({})", (Object)nativeProvider.name(), (Object)(result == null ? "无返回" : result.getErrorMessage()));
            }
            catch (Exception e) {
                log.warn("[backup] 原生数据库备份失败，回落 JDBC: {} ({})", (Object)nativeProvider.name(), (Object)e.getMessage());
            }
        }
        BackupResult result = jdbc.backup(config);
        result.setMode("jdbc");
        if (!"jdbc".equals(mode)) {
            result.setFallback(true);
            result.setFallbackReason("原生工具不可用或执行失败");
        }
        return result;
    }

    public BackupResult backupTables(TableBackupConfig config) {
        TableBackupProvider nativeProvider;
        if (config == null || config.getDatabase() == null) {
            return BackupResult.failure("表备份配置不能为空");
        }
        if (config.getTables() == null || config.getTables().isEmpty()) {
            return BackupResult.failure("表备份必须指定表清单");
        }
        String mode = DatabaseBackupDispatcher.normalizeMode(config.getDatabase().getBackupMode());
        JdbcDatabaseBackupProvider jdbc = DatabaseBackupDispatcher.jdbcProvider();
        if (!"jdbc".equals(mode) && (nativeProvider = this.findTableProvider(config.getDatabase())) != null) {
            try {
                BackupResult result = nativeProvider.backup(config);
                if (result != null && result.isSuccess()) {
                    if (result.getMode() == null) {
                        result.setMode(nativeProvider.name());
                    }
                    return result;
                }
                log.warn("[backup] 原生表备份未成功，回落 JDBC: {} ({})", (Object)nativeProvider.name(), (Object)(result == null ? "无返回" : result.getErrorMessage()));
            }
            catch (Exception e) {
                log.warn("[backup] 原生表备份失败，回落 JDBC: {} ({})", (Object)nativeProvider.name(), (Object)e.getMessage());
            }
        }
        BackupResult result = jdbc.backup(config);
        result.setMode("jdbc");
        if (!"jdbc".equals(mode)) {
            result.setFallback(true);
            result.setFallbackReason("原生工具不可用或执行失败");
        }
        return result;
    }

    public List<String> listTables(DatabaseBackupConfig config) {
        return DatabaseBackupDispatcher.jdbcProvider().listTables(config);
    }

    public DatabaseRestoreResult restoreDatabase(DatabaseRestoreConfig config) {
        return DatabaseBackupDispatcher.jdbcProvider().restore(config);
    }

    private DatabaseBackupProvider findDatabaseProvider(DatabaseBackupConfig config) {
        return DatabaseBackupDispatcher.providers(DatabaseBackupProvider.class).stream().filter(provider -> !"jdbc".equalsIgnoreCase(provider.name())).filter(provider -> provider.supports(config.getJdbcUrl())).filter(provider -> provider.available(config.getToolConfig())).max(Comparator.comparingInt(DatabaseBackupProvider::order)).orElse(null);
    }

    private TableBackupProvider findTableProvider(DatabaseBackupConfig database) {
        return DatabaseBackupDispatcher.providers(TableBackupProvider.class).stream().filter(provider -> !"jdbc".equalsIgnoreCase(provider.name())).filter(provider -> provider.supports(database.getJdbcUrl())).filter(provider -> provider.available(database.getToolConfig())).max(Comparator.comparingInt(TableBackupProvider::order)).orElse(null);
    }

    private static <T> List<T> providers(Class<T> type) {
        ServiceProvider<T> serviceProvider = ServiceProvider.of(type);
        List<T> result = new ArrayList<>();
        for (String name : serviceProvider.getExtensions()) {
            T extension = serviceProvider.getExtension(name);
            if (extension == null) {
                continue;
            }
            result.add(extension);
        }
        return result;
    }

    private static JdbcDatabaseBackupProvider jdbcProvider() {
        List<DatabaseBackupProvider> providers = DatabaseBackupDispatcher.providers(DatabaseBackupProvider.class);
        // 只认通用 JDBC 实现（name=jdbc）。h2/sqlite/sqlserver 等产品实现都是它的子类，
        // 取「第一个子类」会把整库备份路由到对应产品的 exportDatabase（SQLite 即 VACUUM INTO），
        // 在 MySQL 上直接报语法错误；表级/恢复同样受影响。
        for (DatabaseBackupProvider provider : providers) {
            if (provider instanceof JdbcDatabaseBackupProvider jdbc && "jdbc".equalsIgnoreCase(provider.name())) {
                return jdbc;
            }
        }
        // 退化：没有任何 name=jdbc 的实现时保持旧行为，取任一 JDBC 子类。
        for (DatabaseBackupProvider provider : providers) {
            if (provider instanceof JdbcDatabaseBackupProvider jdbc) {
                return jdbc;
            }
        }
        return new JdbcDatabaseBackupProvider();
    }

    private static String normalizeMode(String mode) {
        String value;
        return switch (value = mode == null ? "auto" : mode.trim().toLowerCase(Locale.ROOT)) {
            case "native", "jdbc" -> value;
            default -> "auto";
        };
    }
}

