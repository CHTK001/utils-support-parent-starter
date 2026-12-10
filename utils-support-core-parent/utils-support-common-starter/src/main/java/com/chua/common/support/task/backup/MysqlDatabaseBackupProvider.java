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

public class MysqlDatabaseBackupProvider
extends JdbcDatabaseBackupProvider {
    @Override
    public String name() {
        return "mysql";
    }

    @Override
    public boolean supports(String jdbcUrl) {
        return "mysql".equals(DatabaseProducts.detect(jdbcUrl));
    }

    @Override
    public boolean available(DatabaseToolConfig toolConfig) {
        return NativeCommandRunner.locate("mysqldump", toolConfig) != null;
    }

    @Override
    public int order() {
        return 100;
    }

    @Override
    protected JdbcDatabaseBackupProvider.ExportOutcome exportDatabase(DatabaseBackupConfig config, Path todayDir, List<Path> files, String dbName) throws Exception {
        NativeCommandRunner.Result result;
        Path executable = NativeCommandRunner.locate("mysqldump", config.getToolConfig());
        if (executable == null) {
            throw new IllegalStateException("未找到 mysqldump，请配置 MySQL 客户端工具目录或在 PATH 中安装");
        }
        String[] endpoint = JdbcUrlSupport.endpoint(config.getJdbcUrl(), 3306);
        Path target = todayDir.resolve("database.sql");
        ArrayList<String> command = new ArrayList<String>();
        command.add(executable.toString());
        command.add("--single-transaction");
        command.add("--quick");
        command.add("--routines");
        command.add("--triggers");
        command.add("--events");
        command.add("--no-tablespaces");
        command.add("--host=" + endpoint[0]);
        command.add("--port=" + endpoint[1]);
        if (config.getUsername() != null && !config.getUsername().isBlank()) {
            command.add("--user=" + config.getUsername());
        }
        Set<String> tables = config.getIncludeTables() == null ? Set.<String>of() : config.getIncludeTables();
        Set<String> excludes = config.getExcludeTables() == null ? Set.<String>of() : config.getExcludeTables();
        for (String string : excludes) {
            command.add("--ignore-table=" + dbName + "." + string);
        }
        command.add(dbName);
        if (!tables.isEmpty()) {
            command.addAll(tables);
        }
        HashMap<String, String> environment = new HashMap<String, String>();
        if (config.getPassword() != null && !config.getPassword().isEmpty()) {
            environment.put("MYSQL_PWD", config.getPassword());
        }
        if (!(result = NativeCommandRunner.run(command, environment, target, todayDir, this.nativeTimeoutSeconds(config))).success()) {
            throw new IllegalStateException("mysqldump 失败: " + result.error());
        }
        files.add(target);
        return new JdbcDatabaseBackupProvider.ExportOutcome(tables.isEmpty() ? 0 : tables.size(), 0L);
    }

    private long nativeTimeoutSeconds(DatabaseBackupConfig config) {
        return 0L;
    }
}

