/*
 * Decompiled with CFR 0.152.
 */
package com.chua.common.support.task.backup;

import com.chua.common.support.task.backup.BackupResult;
import com.chua.common.support.task.backup.DatabaseBackupConfig;
import com.chua.common.support.task.backup.DatabaseProducts;
import com.chua.common.support.task.backup.DatabaseToolConfig;
import com.chua.common.support.task.backup.JdbcDatabaseBackupProvider;
import com.chua.common.support.task.backup.TableBackupConfig;
import java.nio.file.Path;
import java.sql.Connection;
import com.chua.common.support.database.JdbcUtils;
import java.sql.Statement;
import java.util.List;

public class SqliteDatabaseBackupProvider
extends JdbcDatabaseBackupProvider {
    @Override
    public String name() {
        return "sqlite";
    }

    @Override
    public boolean supports(String jdbcUrl) {
        return "sqlite".equals(DatabaseProducts.detect(jdbcUrl));
    }

    @Override
    public boolean available(DatabaseToolConfig toolConfig) {
        return true;
    }

    @Override
    public int order() {
        return 100;
    }

    @Override
    protected JdbcDatabaseBackupProvider.ExportOutcome exportDatabase(DatabaseBackupConfig config, Path todayDir, List<Path> files, String dbName) throws Exception {
        Path target = todayDir.resolve("database.sqlite");
        String path = target.toAbsolutePath().toString().replace("'", "''");
        try (Connection connection = this.open(config);
             Statement statement = connection.createStatement();){
            statement.execute("VACUUM INTO '" + path + "'");
        }
        files.add(target);
        return new JdbcDatabaseBackupProvider.ExportOutcome(0, 0L);
    }

    @Override
    public BackupResult backup(TableBackupConfig config) {
        BackupResult result = new JdbcDatabaseBackupProvider().backup(config);
        result.setMode("jdbc");
        result.setFallback(true);
        result.setFallbackReason("SQLite 表级备份使用 JDBC 导出");
        return result;
    }

    private Connection open(DatabaseBackupConfig config) throws Exception {
        if (config.getUsername() == null || config.getUsername().isBlank()) {
            return JdbcUtils.getConnection(config.getJdbcUrl());
        }
        return JdbcUtils.getConnection(config.getJdbcUrl(), config.getUsername(), config.getPassword());
    }
}

