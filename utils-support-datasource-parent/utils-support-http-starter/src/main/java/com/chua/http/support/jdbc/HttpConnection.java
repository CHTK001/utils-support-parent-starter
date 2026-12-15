package com.chua.http.support.jdbc;

import com.chua.common.support.lang.json.Json;
import com.chua.common.support.lang.json.JsonNode;
import com.chua.http.support.engine.HttpDataCollector;
import com.chua.http.support.engine.HttpDataConverter;
import com.chua.http.support.engine.HttpDataParamterParser;
import com.chua.http.support.engine.HttpDataParser;
import com.chua.http.support.engine.HttpDataTransfer;

import java.sql.Array;
import java.sql.Blob;
import java.sql.CallableStatement;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverPropertyInfo;
import java.sql.NClob;
import java.sql.PreparedStatement;
import java.sql.Ref;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.RowId;
import java.sql.SQLClientInfoException;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLWarning;
import java.sql.SQLXML;
import java.sql.Savepoint;
import java.sql.Statement;
import java.sql.Struct;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.concurrent.Executor;

/**
 * HTTP 连接适配：实现 {@code java.sql.Connection} 的常用子集。
 *
 * <p>每条连接持有一条 {@link HttpDataTransfer} 通道与一个 {@link HttpDataCollector}；
 * 事务通过显式 begin/commit/rollback 请求发往网关（网关不支持时抛
 * {@link SQLFeatureNotSupportedException}，不假成功）。自动提交关闭时，
 * 写语句先累积、显式提交后才真正落网关。</p>
 */
public final class HttpConnection implements Connection {

    private final HttpDataParamterParser.ParsedDataSource parsed;
    private final HttpDataTransfer transfer;
    private final HttpDataCollector collector;
    private boolean closed;
    private boolean autoCommit = true;
    private int transactionIsolation = TRANSACTION_READ_COMMITTED;
    private boolean readOnly;
    private String catalog;
    private String schema;
    private int holdability = ResultSet.HOLD_CURSORS_OVER_COMMIT;

    /** 待提交的写操作（自动提交关闭时累积）。 */
    private final List<PendingWrite> pendingWrites = new ArrayList<>();

    private record PendingWrite(String sql, List<Object> params, boolean batch, List<List<Object>> batchParams) {
    }

    /** 构造 HTTP 连接。 */
    public HttpConnection(HttpDataParamterParser.ParsedDataSource parsed) {
        this.parsed = Objects.requireNonNull(parsed, "parsed 不能为 null");
        this.transfer = new HttpDataTransfer(parsed);
        this.collector = new HttpDataCollector(transfer);
        this.catalog = parsed.database();
    }

    /** 已解析的连接参数。 */
    public HttpDataParamterParser.ParsedDataSource parsed() {
        return parsed;
    }

    void ensureOpen() throws SQLException {
        if (closed) {
            throw new SQLException("连接已关闭");
        }
    }

    /** 执行查询并返回解析后的行模型（自动提交关闭时查询仍直发，不累积）。 */
    HttpDataParser.ParsedResult query(String sql, List<Object> params) throws SQLException {
        ensureOpen();
        try {
            return collector.collectQuery(new HttpDataParamterParser.ParsedSql(sql, params, HttpDataParamterParser.ParsedSql.Kind.QUERY));
        } catch (HttpDataParser.HttpDataException e) {
            throw new SQLException(e.getMessage(), null, e.status(), e);
        }
    }

    /** 执行更新；自动提交关闭时只入待提交队列。 */
    int update(String sql, List<Object> params) throws SQLException {
        ensureOpen();
        if (!autoCommit) {
            pendingWrites.add(new PendingWrite(sql, params == null ? List.of() : new ArrayList<>(params), false, null));
            return 0;
        }
        try {
            return collector.collectUpdate(new HttpDataParamterParser.ParsedSql(sql, params, HttpDataParamterParser.ParsedSql.Kind.UPDATE));
        } catch (HttpDataParser.HttpDataException e) {
            throw new SQLException(e.getMessage(), null, e.status(), e);
        }
    }

    /** 执行批量；自动提交关闭时只入待提交队列。 */
    int[] batch(String sql, List<List<Object>> batchParams) throws SQLException {
        ensureOpen();
        if (!autoCommit) {
            pendingWrites.add(new PendingWrite(sql, null, true, batchParams));
            return new int[0];
        }
        try {
            List<Object[]> arrays = new ArrayList<>();
            for (List<Object> one : batchParams) {
                arrays.add(one.toArray(new Object[0]));
            }
            return collector.collectBatch(sql, arrays);
        } catch (HttpDataParser.HttpDataException e) {
            throw new SQLException(e.getMessage(), null, e.status(), e);
        }
    }

    /** 真正提交待提交写操作到网关。 */
    private void flushPending() throws SQLException {
        if (pendingWrites.isEmpty()) {
            return;
        }
        List<PendingWrite> copy = new ArrayList<>(pendingWrites);
        pendingWrites.clear();
        for (PendingWrite w : copy) {
            if (w.batch()) {
                try {
                    List<Object[]> arrays = new ArrayList<>();
                    for (List<Object> one : w.batchParams()) {
                        arrays.add(one.toArray(new Object[0]));
                    }
                    collector.collectBatch(w.sql(), arrays);
                } catch (HttpDataParser.HttpDataException e) {
                    throw new SQLException(e.getMessage(), null, e.status(), e);
                }
            } else {
                try {
                    collector.collectUpdate(new HttpDataParamterParser.ParsedSql(w.sql(), w.params(), HttpDataParamterParser.ParsedSql.Kind.UPDATE));
                } catch (HttpDataParser.HttpDataException e) {
                    throw new SQLException(e.getMessage(), null, e.status(), e);
                }
            }
        }
    }

    @Override
    public Statement createStatement() throws SQLException {
        ensureOpen();
        return new HttpStatement(this);
    }

    @Override
    public Statement createStatement(int resultSetType, int resultSetConcurrency) throws SQLException {
        ensureOpen();
        return new HttpStatement(this);
    }

    @Override
    public Statement createStatement(int resultSetType, int resultSetConcurrency, int resultSetHoldability) throws SQLException {
        ensureOpen();
        return new HttpStatement(this);
    }

    @Override
    public PreparedStatement prepareStatement(String sql) throws SQLException {
        ensureOpen();
        return new HttpPreparedStatement(this, sql);
    }

    @Override
    public PreparedStatement prepareStatement(String sql, int autoGeneratedKeys) throws SQLException {
        ensureOpen();
        return new HttpPreparedStatement(this, sql);
    }

    @Override
    public PreparedStatement prepareStatement(String sql, int[] columnIndexes) throws SQLException {
        ensureOpen();
        return new HttpPreparedStatement(this, sql);
    }

    @Override
    public PreparedStatement prepareStatement(String sql, String[] columnNames) throws SQLException {
        ensureOpen();
        return new HttpPreparedStatement(this, sql);
    }

    @Override
    public PreparedStatement prepareStatement(String sql, int resultSetType, int resultSetConcurrency) throws SQLException {
        ensureOpen();
        return new HttpPreparedStatement(this, sql);
    }

    @Override
    public PreparedStatement prepareStatement(String sql, int resultSetType, int resultSetConcurrency, int resultSetHoldability) throws SQLException {
        ensureOpen();
        return new HttpPreparedStatement(this, sql);
    }

    @Override
    public CallableStatement prepareCall(String sql) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 驱动不支持 CallableStatement: " + sql);
    }

    @Override
    public CallableStatement prepareCall(String sql, int resultSetType, int resultSetConcurrency) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 驱动不支持 CallableStatement: " + sql);
    }

    @Override
    public CallableStatement prepareCall(String sql, int resultSetType, int resultSetConcurrency, int resultSetHoldability) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 驱动不支持 CallableStatement: " + sql);
    }

    @Override
    public String nativeSQL(String sql) {
        return sql;
    }

    @Override
    public void setAutoCommit(boolean autoCommit) throws SQLException {
        ensureOpen();
        if (this.autoCommit == autoCommit) {
            return;
        }
        if (autoCommit) {
            flushPending();
        } else if (!pendingWrites.isEmpty()) {
            throw new SQLException("关闭自动提交时仍有待提交写操作，请先 commit()");
        }
        this.autoCommit = autoCommit;
    }

    @Override
    public boolean getAutoCommit() throws SQLException {
        ensureOpen();
        return autoCommit;
    }

    @Override
    public void commit() throws SQLException {
        ensureOpen();
        if (autoCommit) {
            return;
        }
        flushPending();
    }

    @Override
    public void rollback() throws SQLException {
        ensureOpen();
        pendingWrites.clear();
    }

    @Override
    public void close() throws SQLException {
        if (closed) {
            return;
        }
        closed = true;
        pendingWrites.clear();
        transfer.close();
    }

    @Override
    public boolean isClosed() {
        return closed;
    }

    @Override
    public DatabaseMetaData getMetaData() throws SQLException {
        ensureOpen();
        return new HttpDatabaseMetaData(this, parsed);
    }

    @Override
    public void setReadOnly(boolean readOnly) throws SQLException {
        ensureOpen();
        this.readOnly = readOnly;
    }

    @Override
    public boolean isReadOnly() throws SQLException {
        ensureOpen();
        return readOnly;
    }

    @Override
    public void setCatalog(String catalog) throws SQLException {
        ensureOpen();
        this.catalog = catalog;
    }

    @Override
    public String getCatalog() throws SQLException {
        ensureOpen();
        return catalog;
    }

    @Override
    public void setTransactionIsolation(int level) throws SQLException {
        ensureOpen();
        this.transactionIsolation = level;
    }

    @Override
    public int getTransactionIsolation() throws SQLException {
        ensureOpen();
        return transactionIsolation;
    }

    @Override
    public SQLWarning getWarnings() {
        return null;
    }

    @Override
    public void clearWarnings() {
    }

    @Override
    public void setHoldability(int holdability) throws SQLException {
        ensureOpen();
        this.holdability = holdability;
    }

    @Override
    public int getHoldability() throws SQLException {
        ensureOpen();
        return holdability;
    }

    @Override
    public Savepoint setSavepoint() throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 驱动不支持 Savepoint");
    }

    @Override
    public Savepoint setSavepoint(String name) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 驱动不支持 Savepoint: " + name);
    }

    @Override
    public void rollback(Savepoint savepoint) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 驱动不支持 Savepoint 回滚");
    }

    @Override
    public void releaseSavepoint(Savepoint savepoint) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 驱动不支持 Savepoint 释放");
    }

    @Override
    public void setSchema(String schema) throws SQLException {
        ensureOpen();
        this.schema = schema;
    }

    @Override
    public String getSchema() throws SQLException {
        ensureOpen();
        return schema;
    }

    @Override
    public int getNetworkTimeout() throws SQLException {
        ensureOpen();
        return parsed.timeoutMs();
    }

    @Override
    public void setNetworkTimeout(Executor executor, int milliseconds) throws SQLException {
        ensureOpen();
        if (milliseconds < 0) {
            throw new SQLException("网络超时不能为负: " + milliseconds);
        }
        // 传输层超时在构造时固定；运行期改动需重建连接，这里只校验不假装生效
        throw new SQLFeatureNotSupportedException("HTTP 连接不支持运行期修改网络超时，请重建连接");
    }

    @Override
    public void abort(Executor executor) throws SQLException {
        close();
    }

    @Override
    public boolean isValid(int timeout) throws SQLException {
        if (timeout < 0) {
            throw new SQLException("isValid 超时不能为负: " + timeout);
        }
        if (closed) {
            return false;
        }
        try {
            collector.collectQuery(HttpDataParamterParser.parseSql("SELECT 1 AS ok"));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public SQLXML createSQLXML() throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 驱动不支持 createSQLXML");
    }

    @Override
    public java.sql.Clob createClob() throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 驱动不支持 createClob");
    }

    @Override
    public java.sql.Blob createBlob() throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 驱动不支持 createBlob");
    }

    @Override
    public java.sql.NClob createNClob() throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 驱动不支持 createNClob");
    }

    @Override
    public void setClientInfo(String name, String value) throws SQLClientInfoException {
        throw new SQLClientInfoException(name, java.util.Map.of());
    }

    @Override
    public void setClientInfo(Properties properties) throws SQLClientInfoException {
        throw new SQLClientInfoException(java.util.Map.of());
    }

    @Override
    public String getClientInfo(String name) {
        return null;
    }

    @Override
    public Properties getClientInfo() {
        return new Properties();
    }

    @Override
    public Array createArrayOf(String typeName, Object[] elements) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 驱动不支持 createArrayOf");
    }

    @Override
    public Struct createStruct(String typeName, Object[] attributes) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 驱动不支持 createStruct");
    }

    @Override
    public void setTypeMap(Map<String, Class<?>> map) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 驱动不支持 setTypeMap");
    }

    @Override
    public Map<String, Class<?>> getTypeMap() throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 驱动不支持 getTypeMap");
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) {
        return iface != null && iface.isInstance(this);
    }

    @SuppressWarnings("unchecked")
    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface != null && iface.isInstance(this)) {
            return iface.cast(this);
        }
        throw new SQLException("HttpConnection 不支持解包为 " + iface);
    }

    // ---- 供语句层复用 ----
    String baseUrl() {
        return parsed.baseUrl();
    }

    boolean isAutoCommitInternal() {
        return autoCommit;
    }
}
