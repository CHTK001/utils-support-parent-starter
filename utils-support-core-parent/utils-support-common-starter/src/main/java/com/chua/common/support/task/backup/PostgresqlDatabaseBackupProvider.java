/*
 * Decompiled with CFR 0.152.
 */
package com.chua.common.support.task.backup;

import com.chua.common.support.task.backup.DatabaseBackupConfig;
import com.chua.common.support.task.backup.DatabaseProducts;
import com.chua.common.support.task.backup.DatabaseToolConfig;
import com.chua.common.support.task.backup.JdbcDatabaseBackupProvider;
import com.chua.common.support.task.backup.JdbcUrlSupport;
import com.chua.common.support.task.backup.NativeCommandRunner;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Set;

public class PostgresqlDatabaseBackupProvider
extends JdbcDatabaseBackupProvider {
    @Override
    public String name() {
        return "postgresql";
    }

    @Override
    public boolean supports(String jdbcUrl) {
        return "postgresql".equals(DatabaseProducts.detect(jdbcUrl));
    }

    @Override
    public boolean available(DatabaseToolConfig toolConfig) {
        return NativeCommandRunner.locate("pg_dump", toolConfig) != null;
    }

    @Override
    public int order() {
        return 100;
    }

    @Override
    protected JdbcDatabaseBackupProvider.ExportOutcome exportDatabase(DatabaseBackupConfig config, Path todayDir, List<Path> files, String dbName) throws Exception {
        NativeCommandRunner.Result result;
        Path executable = NativeCommandRunner.locate("pg_dump", config.getToolConfig());
        if (executable == null) {
            throw new IllegalStateException("未找到 pg_dump，请配置 PostgreSQL 客户端工具目录或在 PATH 中安装");
        }
        String[] endpoint = JdbcUrlSupport.endpoint(config.getJdbcUrl(), 5432);
        Path target = todayDir.resolve("database.sql");
        ArrayList<String> command = new ArrayList<String>();
        command.add(executable.toString());
        command.add("--no-owner");
        command.add("--no-privileges");
        command.add("--host=" + endpoint[0]);
        command.add("--port=" + endpoint[1]);
        if (config.getUsername() != null && !config.getUsername().isBlank()) {
            command.add("--username=" + config.getUsername());
        }
        command.add("--file=" + String.valueOf(target));
        Set<String> tables = config.getIncludeTables() == null ? Set.<String>of() : config.getIncludeTables();
        for (String string : tables) {
            String qualified = config.getSchema() == null || config.getSchema().isBlank() ? string : config.getSchema() + "." + string;
            command.add("--table=" + qualified);
        }
        command.add(dbName);
        HashMap<String, String> environment = new HashMap<String, String>();
        if (config.getPassword() != null && !config.getPassword().isEmpty()) {
            environment.put("PGPASSWORD", config.getPassword());
        }
        if (!(result = NativeCommandRunner.run(command, environment, target, todayDir, 0L)).success()) {
            throw new IllegalStateException("pg_dump 失败: " + result.error());
        }
        files.add(target);
        return new JdbcDatabaseBackupProvider.ExportOutcome(tables.isEmpty() ? 0 : tables.size(), 0L);
    }
}

