/*
 * Decompiled with CFR 0.152.
 */
package com.chua.common.support.task.backup;

import com.chua.common.support.task.backup.BackupResult;
import com.chua.common.support.task.backup.DatabaseBackupConfig;
import com.chua.common.support.task.backup.DatabaseProducts;
import com.chua.common.support.task.backup.DatabaseToolConfig;
import com.chua.common.support.task.backup.JdbcDatabaseBackupProvider;
import com.chua.common.support.task.backup.JdbcUrlSupport;
import com.chua.common.support.task.backup.NativeCommandRunner;
import com.chua.common.support.task.backup.TableBackupConfig;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

public class SqlServerDatabaseBackupProvider
extends JdbcDatabaseBackupProvider {
    @Override
    public String name() {
        return "sqlserver";
    }

    @Override
    public boolean supports(String jdbcUrl) {
        if (!"sqlserver".equals(DatabaseProducts.detect(jdbcUrl))) {
            return false;
        }
        String host = JdbcUrlSupport.endpoint(jdbcUrl, 1433)[0];
        return this.isLocalHost(host);
    }

    @Override
    public boolean available(DatabaseToolConfig toolConfig) {
        return NativeCommandRunner.locate("sqlcmd", toolConfig) != null;
    }

    @Override
    public int order() {
        return 100;
    }

    @Override
    public BackupResult backup(TableBackupConfig config) {
        BackupResult result = new JdbcDatabaseBackupProvider().backup(config);
        result.setMode("jdbc");
        result.setFallback(true);
        result.setFallbackReason("SQL Server 表级备份使用 JDBC 导出");
        return result;
    }

    @Override
    protected JdbcDatabaseBackupProvider.ExportOutcome exportDatabase(DatabaseBackupConfig config, Path todayDir, List<Path> files, String dbName) throws Exception {
        NativeCommandRunner.Result result;
        Path executable = NativeCommandRunner.locate("sqlcmd", config.getToolConfig());
        if (executable == null) {
            throw new IllegalStateException("未找到 sqlcmd，请配置 SQL Server 客户端工具目录或在 PATH 中安装");
        }
        String[] endpoint = JdbcUrlSupport.endpoint(config.getJdbcUrl(), 1433);
        Path target = todayDir.resolve("database.bak");
        Path log = todayDir.resolve("sqlcmd.log");
        String server = endpoint[1] == null || endpoint[1].isBlank() ? endpoint[0] : endpoint[0] + "," + endpoint[1];
        String database = dbName == null ? "" : dbName.replace("]", "]]");
        String path = target.toAbsolutePath().toString().replace("'", "''");
        String query = "BACKUP DATABASE [" + database + "] TO DISK = N'" + path + "' WITH INIT, COMPRESSION";
        ArrayList<String> command = new ArrayList<String>();
        command.add(executable.toString());
        command.add("-S");
        command.add(server);
        if (config.getUsername() == null || config.getUsername().isBlank()) {
            command.add("-E");
        } else {
            command.add("-U");
            command.add(config.getUsername());
        }
        command.add("-b");
        command.add("-Q");
        command.add(query);
        HashMap<String, String> environment = new HashMap<String, String>();
        if (config.getPassword() != null && !config.getPassword().isEmpty()) {
            environment.put("SQLCMDPASSWORD", config.getPassword());
        }
        if (!(result = NativeCommandRunner.run(command, environment, log, todayDir, 0L)).success()) {
            throw new IllegalStateException("sqlcmd 备份失败: " + result.error());
        }
        if (!Files.isRegularFile(target, new LinkOption[0]) || Files.size(target) <= 0L) {
            throw new IllegalStateException("sqlcmd 已返回但未生成备份文件: " + String.valueOf(target));
        }
        Files.deleteIfExists(log);
        files.add(target);
        return new JdbcDatabaseBackupProvider.ExportOutcome(0, 0L);
    }

    private boolean isLocalHost(String host) {
        if (host == null || host.isBlank()) {
            return false;
        }
        String value = host.trim().toLowerCase(Locale.ROOT);
        if ("localhost".equals(value) || "127.0.0.1".equals(value) || "::1".equals(value)) {
            return true;
        }
        try {
            InetAddress local = InetAddress.getLocalHost();
            return value.equals(local.getHostName().toLowerCase(Locale.ROOT)) || value.equals(local.getHostAddress());
        }
        catch (Exception e) {
            return false;
        }
    }
}

