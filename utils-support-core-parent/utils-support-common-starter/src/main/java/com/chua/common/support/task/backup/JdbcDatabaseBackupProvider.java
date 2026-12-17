/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  com.chua.common.support.spi.ServiceProvider
 *  com.chua.common.support.spi.annotations.Spi
 *  com.chua.common.support.utils.CollectionUtils
 *  lombok.Generated
 *  org.slf4j.Logger
 *  org.slf4j.LoggerFactory
 */
package com.chua.common.support.task.backup;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.task.backup.BackupConfig;
import com.chua.common.support.task.backup.BackupEvent;
import com.chua.common.support.task.backup.BackupHistoryRecord;
import com.chua.common.support.task.backup.BackupHistoryStore;
import com.chua.common.support.task.backup.BackupListener;
import com.chua.common.support.task.backup.BackupManifest;
import com.chua.common.support.task.backup.BackupRemoteConfig;
import com.chua.common.support.task.backup.BackupResult;
import com.chua.common.support.task.backup.BackupUploader;
import com.chua.common.support.task.backup.BackupVerifier;
import com.chua.common.support.task.backup.DatabaseBackupConfig;
import com.chua.common.support.task.backup.DatabaseBackupProvider;
import com.chua.common.support.task.backup.DatabaseRestoreConfig;
import com.chua.common.support.task.backup.DatabaseRestoreResult;
import com.chua.common.support.task.backup.DatabaseRestoreStrategy;
import com.chua.common.support.task.backup.DatabaseToolConfig;
import com.chua.common.support.task.backup.DefaultDailyBackupProvider;
import com.chua.common.support.task.backup.JsonlBackupHistoryStore;
import com.chua.common.support.task.backup.TableBackupConfig;
import com.chua.common.support.task.backup.TableBackupProvider;
import com.chua.common.support.utils.CollectionUtils;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.CopyOption;
import java.nio.file.FileVisitOption;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileTime;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import com.chua.common.support.database.JdbcUtils;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import lombok.Generated;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Spi(value={"database"})
public class JdbcDatabaseBackupProvider
implements DatabaseBackupProvider,
TableBackupProvider {
    @Generated
    private static final Logger log = LoggerFactory.getLogger(JdbcDatabaseBackupProvider.class);
    private static final String TYPE = "database";
    private static final String ARCHIVE_DIR = "archive";
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSSSSSSSS");
    private static final String FILE_PREFIX = "database-";
    private static final String DEFAULT_DB_NAME = "database";
    static final Set<String> SYSTEM_SCHEMAS = Set.of("information_schema", "sys", "system", "pg_catalog", "performance_schema", "mysql");
    private static final Set<String> DECIMAL_TYPE_NAMES = Set.of("DECIMAL", "NUMERIC");
    private static final Set<String> CHARACTER_TYPE_NAMES = Set.of("CHAR", "CHARACTER", "VARCHAR", "VARCHAR2", "CHARACTER VARYING", "NCHAR", "NVARCHAR", "NATIONAL CHAR", "NATIONAL CHARACTER", "NATIONAL CHARACTER VARYING", "BINARY", "VARBINARY", "BINARY VARYING");

    static boolean isDatabaseArtifactName(String name) {
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        return !(!name.startsWith(FILE_PREFIX) && !name.startsWith("database.") || !lower.endsWith(".sql") && !lower.endsWith(".sqlite") && !lower.endsWith(".bak"));
    }

    @Override
    public String name() {
        return "jdbc";
    }

    @Override
    public boolean supports(String jdbcUrl) {
        return true;
    }

    @Override
    public boolean available(DatabaseToolConfig toolConfig) {
        return true;
    }

    @Override
    public BackupResult backup(DatabaseBackupConfig config) {
        return this.execute(config);
    }

    @Override
    public BackupResult backup(TableBackupConfig config) {
        if (config == null || config.getDatabase() == null) {
            return BackupResult.failure("表备份配置不能为空");
        }
        if (config.getTables() == null || config.getTables().isEmpty()) {
            return BackupResult.failure("表备份必须指定表清单");
        }
        DatabaseBackupConfig database = config.getDatabase().toBuilder().includeTables(new LinkedHashSet<String>(config.getTables())).build();
        return this.execute(database);
    }

    @Override
    public int order() {
        return Integer.MIN_VALUE;
    }

    public BackupResult execute(DatabaseBackupConfig config) {
        long start = System.currentTimeMillis();
        LocalDateTime startedAt = LocalDateTime.now();
        BackupHistoryStore historyStore = this.resolveHistoryStore(config);
        Path batchDir = null;
        boolean exported = false;
        try {
            this.validate(config);
            String dbName = this.extractDbName(config.getJdbcUrl());
            Files.createDirectories(config.getBackupDir(), new FileAttribute[0]);
            batchDir = Files.createDirectory(config.getBackupDir().resolve(FILE_PREFIX + LocalDate.now().format(DATE_FMT) + "-" + startedAt.format(TS_FMT) + "-" + String.valueOf(UUID.randomUUID())), new FileAttribute[0]);
            ArrayList<Path> files = new ArrayList<Path>();
            this.fire(config, this.event(config, dbName, "START").build());
            ExportOutcome outcome = this.exportDatabase(config, batchDir, files, dbName);
            Path manifestFile = null;
            if (config.isWriteManifest()) {
                manifestFile = this.writeManifest(batchDir, files, dbName);
            }
            exported = true;
            if (config.isCompressArchives()) {
                this.archiveYesterday(config);
            }
            this.cleanExpiredDatabase(config);
            long duration = System.currentTimeMillis() - start;
            long totalSize = files.stream().mapToLong(JdbcDatabaseBackupProvider::sizeOf).sum();
            BackupResult result = BackupResult.success(batchDir, files, totalSize, duration, manifestFile);
            ArrayList<Path> uploadFiles = new ArrayList<Path>(files);
            if (manifestFile != null) {
                uploadFiles.add(manifestFile);
            }
            this.uploadRemote(config, uploadFiles);
            this.fire(config, this.event(config, dbName, "SUCCESS").result(result).totalTables(outcome.tables()).finishedTables(outcome.tables()).totalRows(outcome.rows()).build());
            this.recordHistory(historyStore, config, dbName, true, result, null, startedAt, duration);
            return result;
        }
        catch (Exception e) {
            if (!exported && batchDir != null) {
                JdbcDatabaseBackupProvider.deleteDirectory(batchDir);
            }
            log.error("[backup] 数据库备份失败: {}", (Object)e.getMessage(), (Object)e);
            BackupResult failure = BackupResult.failure("数据库备份失败: " + e.getMessage());
            this.fire(config, BackupEvent.builder().type("database").time(LocalDateTime.now()).phase("FAILURE").result(failure).errorMessage(e.getMessage()).build());
            this.recordHistory(historyStore, config, null, false, failure, e.getMessage(), startedAt, System.currentTimeMillis() - start);
            return failure;
        }
    }

    private BackupHistoryStore resolveHistoryStore(DatabaseBackupConfig config) {
        if (config == null) {
            return null;
        }
        BackupHistoryStore store = config.getHistoryStore();
        if (store != null) {
            return store;
        }
        try {
            return config.getBackupDir() == null ? null : new JsonlBackupHistoryStore(config.getBackupDir());
        }
        catch (Exception e) {
            log.warn("[backup] 初始化备份历史存储失败，本次不记录历史: {}", (Object)e.getMessage());
            return null;
        }
    }

    private void recordHistory(BackupHistoryStore historyStore, DatabaseBackupConfig config, String dbName, boolean success, BackupResult result, String errorMessage, LocalDateTime startedAt, long durationMillis) {
        if (historyStore == null) {
            return;
        }
        try {
            List<Path> files = result == null || result.getFiles() == null ? List.<Path>of() : result.getFiles();
            historyStore.append(new BackupHistoryRecord(UUID.randomUUID().toString(), dbName == null ? this.extractDbName(config.getJdbcUrl()) : dbName, success, result == null || result.getBackupPath() == null ? null : result.getBackupPath().toString(), result == null || result.getManifestFile() == null ? null : result.getManifestFile().toString(), files.size(), files.stream().mapToLong(JdbcDatabaseBackupProvider::sizeOf).sum(), durationMillis, startedAt.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME), LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME), errorMessage));
        }
        catch (Exception e) {
            log.warn("[backup] 写入备份历史失败: {}", (Object)e.getMessage());
        }
    }

    private BackupEvent.BackupEventBuilder event(DatabaseBackupConfig config, String dbName, String phase) {
        return BackupEvent.builder().type("database").dbName(dbName).backupDir(config.getBackupDir()).time(LocalDateTime.now()).phase(phase);
    }

    private void fire(DatabaseBackupConfig config, BackupEvent event) {
        if (config == null) {
            return;
        }
        List<BackupListener> listeners = config.getListeners();
        if (CollectionUtils.isEmpty(listeners)) {
            return;
        }
        for (BackupListener listener : listeners) {
            try {
                switch (event.getPhase()) {
                    case "START": {
                        listener.onStart(event);
                        break;
                    }
                    case "TABLE": {
                        listener.onTableDone(event);
                        break;
                    }
                    case "SUCCESS": {
                        listener.onSuccess(event);
                        break;
                    }
                    case "FAILURE": {
                        listener.onFailure(event);
                        break;
                    }
                    default: {
                        log.warn("[backup] 未知备份事件阶段: {}", (Object)event.getPhase());
                        break;
                    }
                }
            }
            catch (Exception e) {
                log.warn("[backup] 备份监听器 {} 处理 {} 事件失败: {}", new Object[]{listener.getClass().getSimpleName(), event.getPhase(), e.getMessage()});
            }
        }
    }

    @Override
    public DatabaseRestoreResult restore(DatabaseRestoreConfig config) {
        return new DatabaseRestoreStrategy().restore(config);
    }

    public int cleanExpired(BackupConfig config) {
        return new DefaultDailyBackupProvider().cleanExpired(config);
    }

    public List<Path> listBackups(BackupConfig config) {
        return new DefaultDailyBackupProvider().listBackups(config);
    }

    public List<String> listTables(DatabaseBackupConfig config) {
        this.loadDriverIfPresent(config.getDriverClass());
        try (Connection conn = JdbcUtils.getConnection(config.getJdbcUrl(), config.getUsername(), config.getPassword())) {
            return this.listTables(conn, conn.getMetaData(), config);
        } catch (SQLException e) {
            throw new IllegalStateException("读取表清单失败: " + e.getMessage(), e);
        }
    }

    /*
     * WARNING - Removed try catching itself - possible behaviour change.
     */
    protected ExportOutcome exportDatabase(DatabaseBackupConfig config, Path todayDir, List<Path> files, String dbName) throws Exception {
        this.loadDriverIfPresent(config.getDriverClass());
        Path target = todayDir.resolve("database.sql");
        try (Connection conn = JdbcUtils.getConnection(config.getJdbcUrl(), config.getUsername(), config.getPassword());){
            boolean snapshot = config.isConsistentSnapshot();
            if (snapshot) {
                this.beginConsistentSnapshot(conn);
            }
            try {
                DatabaseMetaData meta = conn.getMetaData();
                String quote = this.identifierQuote(meta);
                List<String> tables = this.listTables(conn, meta, config);
                if (snapshot) {
                    this.pinSnapshotTables(conn, tables, quote);
                }
                int finished = 0;
                long totalRows = 0L;
                try (BufferedWriter writer = Files.newBufferedWriter(target, StandardCharsets.UTF_8, new OpenOption[0]);){
                    writer.write("-- 数据库逻辑备份");
                    writer.newLine();
                    writer.write("-- 生成时间: " + String.valueOf(LocalDateTime.now()));
                    writer.newLine();
                    writer.write("-- 数据库: " + dbName);
                    writer.newLine();
                    writer.newLine();
                    boolean nativeStructure = this.writeNativeStructure(writer, conn, meta, quote, tables);
                    for (String table : tables) {
                        long rows = this.writeTable(writer, conn, meta, config, quote, table, nativeStructure);
                        this.fire(config, this.event(config, dbName, "TABLE").table(table).tableRows(rows).totalRows(totalRows += rows).totalTables(tables.size()).finishedTables(++finished).build());
                    }
                }
                files.add(target);
                log.info("[backup] 数据库备份完成: {} 张表 → {}", (Object)tables.size(), (Object)target);
                ExportOutcome exportOutcome = new ExportOutcome(tables.size(), totalRows);
                if (snapshot) {
                    this.endConsistentSnapshot(conn);
                }
                return exportOutcome;
            }
            catch (Throwable throwable) {
                if (snapshot) {
                    this.endConsistentSnapshot(conn);
                }
                throw throwable;
            }
        }
    }

    private void beginConsistentSnapshot(Connection conn) {
        try {
            conn.setAutoCommit(false);
        }
        catch (SQLException e) {
            log.warn("[backup] 关闭自动提交失败，一致性快照降级为驱动默认模式: {}", (Object)e.getMessage());
            return;
        }
        try {
            conn.setTransactionIsolation(4);
        }
        catch (SQLException e) {
            try {
                conn.setTransactionIsolation(8);
                log.info("[backup] 数据库不支持 REPEATABLE_READ，一致性快照回退 SERIALIZABLE");
            }
            catch (SQLException e2) {
                log.warn("[backup] 事务隔离级别升级失败，使用驱动默认级别: {}", (Object)e2.getMessage());
            }
        }
    }

    private void endConsistentSnapshot(Connection conn) {
        try {
            conn.rollback();
        }
        catch (SQLException e) {
            log.warn("[backup] 快照事务回滚失败: {}", (Object)e.getMessage());
        }
        try {
            conn.setAutoCommit(true);
        }
        catch (SQLException e) {
            log.warn("[backup] 恢复自动提交失败: {}", (Object)e.getMessage());
        }
    }

    private void pinSnapshotTables(Connection conn, List<String> tables, String quote) throws SQLException {
        for (String table : tables) {
            Statement statement = conn.createStatement();
            try {
                ResultSet rs = statement.executeQuery("SELECT * FROM " + this.quote(table, quote) + " WHERE 1=0");
                try {
                    while (rs.next()) {
                        rs.getString(1);
                    }
                }
                finally {
                    if (rs == null) {
                        continue;
                    }
                    rs.close();
                }
            }
            finally {
                if (statement == null) {
                    continue;
                }
                statement.close();
            }
        }
    }

    private Path writeManifest(Path todayDir, List<Path> files, String dbName) throws IOException {
        ArrayList<BackupManifest.FileEntry> entries = new ArrayList<BackupManifest.FileEntry>(files.size());
        for (Path file : files) {
            entries.add(new BackupManifest.FileEntry(file.getFileName().toString(), Files.size(file), BackupManifest.sha256Hex(file)));
        }
        BackupManifest manifest = new BackupManifest(dbName, LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME), "SHA-256", entries);
        Path manifestFile = todayDir.resolve("manifest.json");
        Files.writeString(manifestFile, (CharSequence)manifest.toJson(), StandardCharsets.UTF_8, new OpenOption[0]);
        log.info("[backup] 备份清单已写入: {} ({} 个文件)", (Object)manifestFile, (Object)entries.size());
        return manifestFile;
    }

    private long writeTable(BufferedWriter writer, Connection conn, DatabaseMetaData meta, DatabaseBackupConfig config, String quote, String table, boolean nativeStructure) throws SQLException, IOException {
        LinkedHashSet<String> primaryKeys = new LinkedHashSet<String>();
        try (ResultSet rs = meta.getPrimaryKeys(conn.getCatalog(), config.getSchema(), table);){
            while (rs.next()) {
                primaryKeys.add(rs.getString("COLUMN_NAME"));
            }
        }
        if (!nativeStructure) {
            writer.write(this.buildCreateTable(conn, meta, config, quote, table, primaryKeys));
        }
        writer.newLine();
        if (!config.isIncludeData()) {
            return 0L;
        }
        long rows = this.exportRows(writer, conn, config, quote, table);
        writer.newLine();
        return rows;
    }

    private boolean writeNativeStructure(BufferedWriter writer, Connection conn, DatabaseMetaData meta, String quote, List<String> tables) throws SQLException, IOException {
        String product = meta.getDatabaseProductName().toLowerCase(Locale.ROOT);
        if (tables.isEmpty()) {
            return true;
        }
        if (product.contains("mysql") || product.contains("mariadb")) {
            for (String table2 : tables) {
                Statement statement = conn.createStatement();
                try {
                    ResultSet rs = statement.executeQuery("SHOW CREATE TABLE " + this.quote(table2, quote));
                    try {
                        if (!rs.next()) {
                            throw new SQLException("未取得原生建表语句: " + table2);
                        }
                        writer.write(rs.getString(2));
                        writer.write(";\n");
                    }
                    finally {
                        if (rs == null) {
                            continue;
                        }
                        rs.close();
                    }
                }
                finally {
                    if (statement == null) {
                        continue;
                    }
                    statement.close();
                }
            }
            return true;
        }
        if (!"h2".equals(product)) {
            return false;
        }
        String selected = tables.stream().map(table -> this.quote((String)table, quote)).collect(Collectors.joining(", "));
        try (Statement statement = conn.createStatement();
             ResultSet rs = statement.executeQuery("SCRIPT NODATA TABLE " + selected);){
            while (rs.next()) {
                String sql = rs.getString(1).trim();
                if (sql.startsWith("CREATE USER ") || sql.startsWith("SET ") || sql.startsWith("--")) {
                    continue;
                }
                writer.write(sql);
                if (!sql.endsWith(";")) {
                    writer.write(59);
                }
                writer.newLine();
            }
        }
        return true;
    }

    private String buildCreateTable(Connection conn, DatabaseMetaData meta, DatabaseBackupConfig config, String quote, String table, Set<String> primaryKeys) throws SQLException {
        StringBuilder ddl = new StringBuilder();
        ddl.append("CREATE TABLE ").append(this.quote(table, quote)).append(" (\n");
        try (ResultSet rs = meta.getColumns(conn.getCatalog(), config.getSchema(), table, "%");){
            boolean first = true;
            while (rs.next()) {
                String defaultValue;
                String normalized;
                if (!first) {
                    ddl.append(",\n");
                }
                String column = rs.getString("COLUMN_NAME");
                String typeName = rs.getString("TYPE_NAME");
                ddl.append("  ").append(this.quote(column, quote)).append(' ').append(typeName == null ? "TEXT" : typeName);
                int precision = rs.getInt("COLUMN_SIZE");
                int scale = rs.getInt("DECIMAL_DIGITS");
                String string = normalized = typeName == null ? "" : typeName.toUpperCase(Locale.ROOT);
                if (precision > 0 && DECIMAL_TYPE_NAMES.contains(normalized)) {
                    ddl.append('(').append(precision).append(',').append(Math.max(scale, 0)).append(')');
                } else if (precision > 0 && CHARACTER_TYPE_NAMES.contains(normalized)) {
                    ddl.append('(').append(precision).append(')');
                }
                if (rs.getInt("NULLABLE") == 0) {
                    ddl.append(" NOT NULL");
                }
                if ((defaultValue = rs.getString("COLUMN_DEF")) != null) {
                    ddl.append(" DEFAULT ").append(defaultValue);
                }
                first = false;
            }
        }
        if (!primaryKeys.isEmpty()) {
            ddl.append(",\n  PRIMARY KEY (");
            boolean first = true;
            for (String pk : primaryKeys) {
                if (!first) {
                    ddl.append(", ");
                }
                ddl.append(this.quote(pk, quote));
                first = false;
            }
            ddl.append(')');
        }
        ddl.append("\n);\n");
        return ddl.toString();
    }

    private long exportRows(BufferedWriter writer, Connection conn, DatabaseBackupConfig config, String quote, String table) throws SQLException, IOException {
        try (Statement statement = conn.createStatement();){
            long l;
            block17: {
                if (config.getFetchSize() != 0) {
                    statement.setFetchSize(config.getFetchSize());
                }
                ResultSet rs = statement.executeQuery("SELECT * FROM " + this.quote(table, quote));
                try {
                    ResultSetMetaData rsm = rs.getMetaData();
                    int columnCount = rsm.getColumnCount();
                    boolean[] binary = new boolean[columnCount + 1];
                    for (int i = 1; i <= columnCount; ++i) {
                        binary[i] = this.isBinaryType(rsm.getColumnType(i));
                    }
                    StringBuilder row = new StringBuilder();
                    int pending = 0;
                    long rows = 0L;
                    while (rs.next()) {
                        ++rows;
                        row.setLength(0);
                        row.append("INSERT INTO ").append(this.quote(table, quote)).append(" VALUES (");
                        for (int i = 1; i <= columnCount; ++i) {
                            if (i > 1) {
                                row.append(", ");
                            }
                            this.appendValue(row, rs, i, binary[i]);
                        }
                        row.append(");\n");
                        writer.write(row.toString());
                        if (++pending < config.getBatchSize()) {
                            continue;
                        }
                        writer.flush();
                        pending = 0;
                    }
                    writer.flush();
                    l = rows;
                    if (rs == null) {
                        break block17;
                    }
                }
                catch (Throwable throwable) {
                    if (rs != null) {
                        try {
                            rs.close();
                        }
                        catch (Throwable throwable2) {
                            throwable.addSuppressed(throwable2);
                        }
                    }
                    throw throwable;
                }
                rs.close();
            }
            return l;
        }
    }

    private void appendValue(StringBuilder row, ResultSet rs, int index, boolean binary) throws SQLException {
        if (binary) {
            byte[] bytes = rs.getBytes(index);
            if (bytes == null) {
                row.append("NULL");
            } else {
                row.append("0x").append(this.hex(bytes));
            }
            return;
        }
        String value = rs.getString(index);
        if (value == null) {
            row.append("NULL");
        } else {
            row.append('\'').append(value.replace("'", "''")).append('\'');
        }
    }

    private boolean isBinaryType(int type) {
        return type == -2 || type == -3 || type == -4 || type == 2004;
    }

    private String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit(b >> 4 & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private List<String> listTables(Connection conn, DatabaseMetaData meta, DatabaseBackupConfig config) throws SQLException {
        Set<String> include = config.getIncludeTables() == null ? Set.<String>of() : config.getIncludeTables();
        Set<String> exclude = config.getExcludeTables() == null ? Set.<String>of() : config.getExcludeTables();
        ArrayList<String> tables = new ArrayList<String>();
        try (ResultSet rs = meta.getTables(conn.getCatalog(), config.getSchema(), "%", new String[]{"TABLE"});){
            while (rs.next()) {
                String schemaName = rs.getString("TABLE_SCHEM");
                if (schemaName != null && SYSTEM_SCHEMAS.contains(schemaName.toLowerCase())) {
                    continue;
                }
                String name = rs.getString("TABLE_NAME");
                if (!include.isEmpty() && !include.contains(name) || exclude.contains(name)) {
                    continue;
                }
                tables.add(name);
            }
        }
        return tables;
    }

    private String identifierQuote(DatabaseMetaData meta) throws SQLException {
        String quote = meta.getIdentifierQuoteString();
        if (quote == null || quote.isBlank() || " ".equals(quote)) {
            return "\"";
        }
        return quote;
    }

    private String quote(String identifier, String quoteString) {
        return quoteString + identifier.replace(quoteString, quoteString + quoteString) + quoteString;
    }

    private void loadDriverIfPresent(String driverClass) {
        if (driverClass == null || driverClass.isBlank()) {
            return;
        }
        try {
            com.chua.common.support.reflection.ReflectUtils.loadClass(driverClass);
        }
        catch (ClassNotFoundException e) {
            log.warn("[backup] 指定驱动类未找到（尝试由 jdbcUrl 自动发现）: {}", (Object)driverClass);
        }
    }

    private String extractDbName(String jdbcUrl) {
        try {
            int semicolon;
            String rest = jdbcUrl.substring(jdbcUrl.indexOf("://") + 3);
            int slash = rest.indexOf(47);
            if (slash < 0) {
                return "database";
            }
            String db = rest.substring(slash + 1);
            int end = db.length();
            int question = db.indexOf(63);
            if (question >= 0) {
                end = question;
            }
            if ((semicolon = db.indexOf(59)) >= 0) {
                end = Math.min(end, semicolon);
            }
            return (db = db.substring(0, end)).isBlank() ? "database" : db;
        }
        catch (Exception e) {
            return "database";
        }
    }

    private void validate(DatabaseBackupConfig config) {
        if (config == null) {
            throw new IllegalArgumentException("DatabaseBackupConfig 不能为空");
        }
        if (config.getJdbcUrl() == null || config.getJdbcUrl().isBlank()) {
            throw new IllegalArgumentException("jdbcUrl 不能为空");
        }
        if (config.getBackupDir() == null) {
            throw new IllegalArgumentException("backupDir 不能为空");
        }
    }

    /*
     * WARNING - Removed try catching itself - possible behaviour change.
     */
    private void archiveYesterday(DatabaseBackupConfig config) {
        try (Stream<Path> dirs = Files.list(config.getBackupDir());){
            for (Path batch : dirs.filter(path -> Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)).toList()) {
                LocalDate date = this.parseDateDir(batch.getFileName().toString());
                if (date == null || !date.isBefore(LocalDate.now())) {
                    continue;
                }
                Path zipFile = config.getBackupDir().resolve(ARCHIVE_DIR).resolve(String.valueOf(batch.getFileName()) + ".zip");
                Path staging = null;
                try {
                    List<Path> files;
                    try (Stream<Path> entries = Files.list(batch);){
                        files = entries.toList();
                    }
                    if (files.stream().anyMatch(file -> !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || !JdbcDatabaseBackupProvider.isDatabaseArtifactName(file.getFileName().toString()) && !file.getFileName().toString().equals("manifest.json")) || !BackupVerifier.verify(batch).success()) {
                        log.warn("[backup] 批次不完整或混有其他产物，保留原目录: {}", (Object)batch);
                        continue;
                    }
                    Files.createDirectories(zipFile.getParent(), new FileAttribute[0]);
                    if (Files.exists(zipFile, new LinkOption[0])) {
                        log.warn("[backup] 归档已存在，不覆盖: {}", (Object)zipFile);
                        continue;
                    }
                    staging = Files.createTempFile(zipFile.getParent(), "database-archive-", ".zip", new FileAttribute[0]);
                    try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(staging, new OpenOption[0]));){
                        for (Path file2 : files) {
                            zip.putNextEntry(new ZipEntry(file2.getFileName().toString()));
                            Files.copy(file2, zip);
                            zip.closeEntry();
                        }
                    }
                    if (!BackupVerifier.verify(staging).success()) {
                        throw new IOException("归档完整性校验未通过");
                    }
                    Files.move(staging, zipFile, new CopyOption[0]);
                    staging = null;
                    JdbcDatabaseBackupProvider.deleteDirectory(batch);
                    if (staging == null) {
                        continue;
                    }
                }
                catch (Exception e) {
                    log.warn("[backup] 批次归档失败，保留原目录 {}: {}", (Object)batch, (Object)e.getMessage());
                    continue;
                }
                finally {
                    if (staging != null) {
                        JdbcDatabaseBackupProvider.quietDelete(staging);
                    }
                }
            }
        }
        catch (IOException e) {
            log.warn("[backup] 扫描数据库批次失败: {}", (Object)e.getMessage());
        }
    }

    static void deleteDirectory(Path dir) {
        try (Stream<Path> walk = Files.walk(dir, new FileVisitOption[0]);){
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.delete(path);
                }
                catch (IOException e) {
                    log.warn("[backup] 删除文件失败: {} - {}", path, (Object)e.getMessage());
                }
            });
        }
        catch (IOException e) {
            log.warn("[backup] 删除目录失败: {} - {}", (Object)dir, (Object)e.getMessage());
        }
    }

    private void uploadRemote(DatabaseBackupConfig config, List<Path> files) {
        BackupRemoteConfig remote = config.getRemote();
        if (remote == null || remote.getHost() == null || remote.getHost().isBlank()) {
            return;
        }
        String protocol = remote.getProtocol() == null || remote.getProtocol().isBlank() ? "sftp" : remote.getProtocol();
        BackupUploader uploader = (BackupUploader)ServiceProvider.of(BackupUploader.class).getExtension(protocol);
        if (uploader == null) {
            log.warn("[backup] 未找到 {} 上传器（SFTP 需引入 utils-support-ssh-starter 模块），跳过远端上传", (Object)protocol);
            return;
        }
        for (Path file : files) {
            uploader.upload(file, remote);
        }
        log.info("[backup] 备份文件已上传至远端 {}@{}:{}", new Object[]{remote.getUsername(), remote.getHost(), remote.getPort()});
    }

    private int cleanExpiredDatabase(DatabaseBackupConfig config) {
        int removed = 0;
        try {
            int ageDays;
            int n = ageDays = config.getMaxAgeDays() > 0 ? config.getMaxAgeDays() : config.getRetentionDays();
            if (ageDays > 0) {
                LocalDate cutoff = LocalDate.now().minusDays(ageDays);
                removed += this.cleanExpiredDateDirs(config.getBackupDir(), cutoff);
                Path archives = config.getBackupDir().resolve(ARCHIVE_DIR);
                if (Files.isDirectory(archives, new LinkOption[0])) {
                    try (Stream<Path> entries = Files.list(archives);){
                        for (Path zip : entries.filter(x$0 -> Files.isRegularFile(x$0, new LinkOption[0])).toList()) {
                            LocalDate date;
                            String name = zip.getFileName().toString();
                            if (!name.endsWith(".zip") || (date = this.parseDateDir(name.substring(0, name.length() - 4))) == null || !date.isBefore(cutoff) || !this.isPureDatabaseArchive(zip)) {
                                continue;
                            }
                            Files.delete(zip);
                            ++removed;
                        }
                    }
                }
            }
            if (config.getMaxBackupCount() > 0) {
                removed += this.enforceMaxBackupCount(config);
            }
        }
        catch (Exception e) {
            log.warn("[backup] 数据库备份过期清理失败: {}", (Object)e.getMessage());
        }
        return removed;
    }

    private int cleanExpiredDateDirs(Path backupDir, LocalDate cutoff) {
        if (backupDir == null || !Files.isDirectory(backupDir, new LinkOption[0])) {
            return 0;
        }
        int removed = 0;
        try (Stream<Path> dirs = Files.list(backupDir);){
            for (Path dir : dirs.filter(x$0 -> Files.isDirectory(x$0, new LinkOption[0])).toList()) {
                LocalDate date = this.parseDateDir(dir.getFileName().toString());
                if (date == null || !date.isBefore(cutoff)) {
                    continue;
                }
                int files = this.cleanDatabaseFilesInDir(dir);
                if (files > 0) {
                    ++removed;
                    log.info("[backup] 清理过期数据库备份: {} ({} 个文件)", (Object)dir, (Object)files);
                }
                if (!JdbcDatabaseBackupProvider.isEmptyDirectory(dir)) {
                    continue;
                }
                JdbcDatabaseBackupProvider.deleteDirectory(dir);
            }
        }
        catch (IOException e) {
            log.warn("[backup] 扫描过期备份目录失败: {}", (Object)e.getMessage());
        }
        return removed;
    }

    private int cleanDatabaseFilesInDir(Path dir) {
        int removed = 0;
        try (Stream<Path> files = Files.list(dir);){
            for (Path file : files.filter(x$0 -> Files.isRegularFile(x$0, new LinkOption[0])).toList()) {
                String name = file.getFileName().toString();
                if (!JdbcDatabaseBackupProvider.isDatabaseArtifactName(name) && !"manifest.json".equalsIgnoreCase(name)) {
                    continue;
                }
                JdbcDatabaseBackupProvider.quietDelete(file);
                ++removed;
            }
        }
        catch (IOException e) {
            log.warn("[backup] 清理过期备份文件失败: {} - {}", (Object)dir, (Object)e.getMessage());
        }
        return removed;
    }

    /*
     * WARNING - void declaration
     */
    private int enforceMaxBackupCount(DatabaseBackupConfig config) {
        int removed = 0;
        Path backupDir = config.getBackupDir();
        ArrayList<BackupUnit> units = new ArrayList<BackupUnit>();
        try (Stream<Path> dirs = Files.list(backupDir);){
            for (Path path : dirs.filter(x$0 -> Files.isDirectory(x$0, new LinkOption[0])).toList()) {
                LocalDate date = this.parseDateDir(path.getFileName().toString());
                if (date == null || this.listDatabaseScripts(path).isEmpty()) {
                    continue;
                }
                units.add(new BackupUnit(date, JdbcDatabaseBackupProvider.backupOrderKey(path), JdbcDatabaseBackupProvider.lastModifiedMillis(path), path, null));
            }
        }
        catch (IOException e) {
            log.warn("[backup] 扫描备份目录失败: {}", (Object)e.getMessage());
        }
        Path archiveDir = backupDir.resolve(ARCHIVE_DIR);
        if (Files.isDirectory(archiveDir, new LinkOption[0])) {
            try (Stream<Path> zips = Files.list(archiveDir);){
                for (Path zip : zips.filter(x$0 -> Files.isRegularFile(x$0, new LinkOption[0])).filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip")).toList()) {
                    String baseName = zip.getFileName().toString().replaceAll("(?i)\\.zip$", "");
                    LocalDate date = this.parseDateDir(baseName);
                    if (date == null || !this.containsDatabaseScripts(zip)) {
                        continue;
                    }
                    units.add(new BackupUnit(date, JdbcDatabaseBackupProvider.backupOrderKey(zip), JdbcDatabaseBackupProvider.lastModifiedMillis(zip), null, zip));
                }
            }
            catch (IOException e) {
                log.warn("[backup] 扫描备份归档失败: {}", (Object)e.getMessage());
            }
        }
        int max = config.getMaxBackupCount();
        if (units.size() <= max) {
            return 0;
        }
        units.sort(Comparator.comparing(BackupUnit::date).thenComparing(BackupUnit::orderKey).thenComparingLong(BackupUnit::modifiedMillis).thenComparing(unit -> (unit.dir() != null ? unit.dir() : unit.zip()).getFileName().toString()).reversed());
        boolean bl = false;
        for (int i = max; i < units.size(); ++i) {
            BackupUnit unit2 = (BackupUnit)units.get(i);
            if (unit2.dir() != null) {
                int files = this.cleanDatabaseFilesInDir(unit2.dir());
                if (files > 0) {
                    ++removed;
                    log.info("[backup] 按最大份数 {} 清理过期备份: {} ({} 个文件)", new Object[]{max, unit2.dir(), files});
                }
                if (!JdbcDatabaseBackupProvider.isEmptyDirectory(unit2.dir())) {
                    continue;
                }
                JdbcDatabaseBackupProvider.deleteDirectory(unit2.dir());
                continue;
            }
            if (this.isPureDatabaseArchive(unit2.zip())) {
                JdbcDatabaseBackupProvider.quietDelete(unit2.zip());
                ++removed;
                log.info("[backup] 按最大份数 {} 清理过期归档: {}", (Object)max, (Object)unit2.zip());
                continue;
            }
            log.warn("[backup] 归档混合了非数据库备份产物，跳过清理: {}", (Object)unit2.zip());
        }
        return removed;
    }

    private List<Path> listDatabaseScripts(Path dir) {
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(p -> {
                String name = p.getFileName().toString();
                return JdbcDatabaseBackupProvider.isDatabaseArtifactName(name);
            }).toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    /*
     * Enabled aggressive block sorting
     * Enabled unnecessary exception pruning
     * Enabled aggressive exception aggregation
     */
    private boolean containsDatabaseScripts(Path zipFile) {
        try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(zipFile, new OpenOption[0]), StandardCharsets.UTF_8);){
            ZipEntry entry;
            String baseName;
            do {
                if ((entry = zip.getNextEntry()) == null) {
                    return false;
                }
            } while (!JdbcDatabaseBackupProvider.isDatabaseArtifactName(baseName = entry.getName().substring(entry.getName().lastIndexOf(47) + 1)));
            boolean bl = true;
            return bl;
        }
        catch (IOException e) {
            log.warn("[backup] 读取归档失败: {} - {}", (Object)zipFile, (Object)e.getMessage());
        }
        return false;
    }

    private static String backupOrderKey(Path path) {
        String name = path.getFileName().toString();
        int timestampStart = FILE_PREFIX.length() + 10 + 1;
        if (name.startsWith(FILE_PREFIX) && name.length() > timestampStart) {
            int end;
            for (end = timestampStart; end < name.length() && Character.isDigit(name.charAt(end)); ++end) {
            }
            if (end - timestampStart >= 14) {
                return name.substring(timestampStart, end);
            }
        }
        return name;
    }

    private static long lastModifiedMillis(Path path) {
        try {
            FileTime time = Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS);
            return time.toMillis();
        }
        catch (IOException e) {
            return 0L;
        }
    }

    /*
     * Enabled aggressive block sorting
     * Enabled unnecessary exception pruning
     * Enabled aggressive exception aggregation
     */
    private boolean isPureDatabaseArchive(Path zipFile) {
        boolean hasScript = false;
        try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(zipFile, new OpenOption[0]), StandardCharsets.UTF_8);){
            block9: {
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    String baseName;
                    if (entry.isDirectory() || "manifest.json".equalsIgnoreCase(baseName = entry.getName().substring(entry.getName().lastIndexOf(47) + 1))) {
                        continue;
                    }
                    if (JdbcDatabaseBackupProvider.isDatabaseArtifactName(baseName)) {
                        hasScript = true;
                        continue;
                    }
                    break block9;
                }
                return hasScript;
            }
            boolean bl = false;
            return bl;
        }
        catch (IOException e) {
            log.warn("[backup] 读取归档失败: {} - {}", (Object)zipFile, (Object)e.getMessage());
            return false;
        }
    }

    private LocalDate parseDateDir(String name) {
        try {
            if (name.startsWith(FILE_PREFIX) && name.length() > FILE_PREFIX.length() + 10) {
                return LocalDate.parse(name.substring(FILE_PREFIX.length(), FILE_PREFIX.length() + 10), DATE_FMT);
            }
            return LocalDate.parse(name, DATE_FMT);
        }
        catch (Exception e) {
            return null;
        }
    }

    private static boolean isEmptyDirectory(Path dir) {
        try (Stream<Path> entries = Files.list(dir)) {
            return entries.findAny().isEmpty();
        } catch (IOException e) {
            return false;
        }
    }

    private static void quietDelete(Path file) {
        try {
            Files.delete(file);
        }
        catch (IOException e) {
            log.warn("[backup] 删除过期备份文件失败: {} - {}", (Object)file, (Object)e.getMessage());
        }
    }

    private BackupConfig toFileConfig(DatabaseBackupConfig config) {
        return BackupConfig.builder().backupDir(config.getBackupDir()).retentionDays(config.getRetentionDays()).compressArchives(config.isCompressArchives()).build();
    }

    private static long sizeOf(Path path) {
        try {
            return Files.size(path);
        }
        catch (IOException e) {
            return 0L;
        }
    }

    record ExportOutcome(int tables, long rows) {
    }

    private record BackupUnit(LocalDate date, String orderKey, long modifiedMillis, Path dir, Path zip) {
    }
}

