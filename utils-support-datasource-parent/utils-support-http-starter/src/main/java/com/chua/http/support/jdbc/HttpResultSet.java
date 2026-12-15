package com.chua.http.support.jdbc;

import com.chua.http.support.engine.HttpDataParser;

import java.io.InputStream;
import java.io.Reader;
import java.math.BigDecimal;
import java.net.URL;
import java.sql.Array;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.Date;
import java.sql.NClob;
import java.sql.Ref;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.RowId;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLWarning;
import java.sql.SQLXML;
import java.sql.Statement;
import java.sql.Time;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * HTTP 结果集：包住解析后的行模型，提供前向只读游标。
 *
 * <p>列查找按「1 起始下标 / 列名精确 / 列名小写」三级命中，
 * 与现有引擎的标签大小写容忍口径一致；越界游标不静默返回 null。</p>
 */
public final class HttpResultSet implements ResultSet {

    private final HttpConnection connection;
    private final List<String> columns;
    private final List<Map<String, Object>> rows;
    private final long total;
    private int cursor = -1;
    private boolean closed;
    private boolean wasNull;

    /** 构造结果集（包住已解析行模型）。 */
    public HttpResultSet(HttpConnection connection, HttpDataParser.ParsedResult result) {
        this.connection = Objects.requireNonNull(connection, "connection 不能为 null");
        Objects.requireNonNull(result, "result 不能为 null");
        this.columns = new ArrayList<>(result.columns());
        this.rows = new ArrayList<>(result.rows());
        this.total = result.total();
        // 列定义缺失时按首行键序补列，保证按名取值不丢列
        if (this.columns.isEmpty() && !this.rows.isEmpty()) {
            this.columns.addAll(this.rows.get(0).keySet());
        }
    }

    private void ensureOpen() throws SQLException {
        if (closed) {
            throw new SQLException("结果集已关闭");
        }
    }

    private Map<String, Object> currentRow() throws SQLException {
        ensureOpen();
        if (cursor < 0 || cursor >= rows.size()) {
            throw new SQLException("没有当前行（游标不在行上）");
        }
        return rows.get(cursor);
    }

    private Object valueAt(int index) throws SQLException {
        Map<String, Object> row = currentRow();
        if (index < 1 || index > columns.size()) {
            throw new SQLException("列下标越界: " + index + "（共 " + columns.size() + " 列）");
        }
        String col = columns.get(index - 1);
        Object v = lookup(row, col);
        wasNull = v == null;
        return v;
    }

    private Object valueAt(String label) throws SQLException {
        Map<String, Object> row = currentRow();
        if (label == null || !row.containsKey(label) && findColumnKey(row, label) == null) {
            throw new SQLException("列不存在: " + label + "（已有列: " + columns + "）");
        }
        Object v = lookup(row, label);
        wasNull = v == null;
        return v;
    }

    private static Object lookup(Map<String, Object> row, String label) {
        if (label == null) {
            return null;
        }
        if (row.containsKey(label)) {
            return row.get(label);
        }
        String lower = label.toLowerCase(Locale.ROOT);
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (e.getKey() != null && e.getKey().toLowerCase(Locale.ROOT).equals(lower)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static String findColumnKey(Map<String, Object> row, String label) {
        if (label == null) {
            return null;
        }
        if (row.containsKey(label)) {
            return label;
        }
        String lower = label.toLowerCase(Locale.ROOT);
        for (String k : row.keySet()) {
            if (k != null && k.toLowerCase(Locale.ROOT).equals(lower)) {
                return k;
            }
        }
        return null;
    }

    // ---- 游标 ----
    @Override
    public boolean next() throws SQLException {
        ensureOpen();
        if (cursor + 1 >= rows.size()) {
            cursor = rows.size();
            return false;
        }
        cursor++;
        return true;
    }

    @Override
    public boolean previous() throws SQLException {
        throw new SQLFeatureNotSupportedException("仅支持前向游标");
    }

    @Override
    public boolean first() throws SQLException {
        throw new SQLFeatureNotSupportedException("仅支持前向游标");
    }

    @Override
    public boolean last() throws SQLException {
        throw new SQLFeatureNotSupportedException("仅支持前向游标");
    }

    @Override
    public boolean absolute(int row) throws SQLException {
        throw new SQLFeatureNotSupportedException("仅支持前向游标");
    }

    @Override
    public boolean relative(int rows) throws SQLException {
        throw new SQLFeatureNotSupportedException("仅支持前向游标");
    }

    @Override
    public boolean isBeforeFirst() throws SQLException {
        ensureOpen();
        return cursor < 0;
    }

    @Override
    public boolean isAfterLast() throws SQLException {
        ensureOpen();
        return cursor >= rows.size();
    }

    @Override
    public boolean isFirst() throws SQLException {
        ensureOpen();
        return cursor == 0 && !rows.isEmpty();
    }

    @Override
    public boolean isLast() throws SQLException {
        ensureOpen();
        return cursor == rows.size() - 1 && !rows.isEmpty();
    }

    @Override
    public void beforeFirst() throws SQLException {
        throw new SQLFeatureNotSupportedException("仅支持前向游标");
    }

    @Override
    public void afterLast() throws SQLException {
        throw new SQLFeatureNotSupportedException("仅支持前向游标");
    }

    @Override
    public int getRow() throws SQLException {
        ensureOpen();
        return cursor >= 0 && cursor < rows.size() ? cursor + 1 : 0;
    }

    // ---- 取值 ----
    @Override
    public Object getObject(int columnIndex) throws SQLException {
        return valueAt(columnIndex);
    }

    @Override
    public Object getObject(String columnLabel) throws SQLException {
        return valueAt(columnLabel);
    }

    @Override
    public Object getObject(int columnIndex, Map<String, Class<?>> map) throws SQLException {
        return getObject(columnIndex);
    }

    @Override
    public Object getObject(String columnLabel, Map<String, Class<?>> map) throws SQLException {
        return getObject(columnLabel);
    }

    @Override
    public <T> T getObject(int columnIndex, Class<T> type) throws SQLException {
        return convert(valueAt(columnIndex), type);
    }

    @Override
    public <T> T getObject(String columnLabel, Class<T> type) throws SQLException {
        return convert(valueAt(columnLabel), type);
    }

    @SuppressWarnings("unchecked")
    private <T> T convert(Object value, Class<T> type) throws SQLException {
        if (value == null || type == null) {
            return null;
        }
        if (type.isInstance(value)) {
            return type.cast(value);
        }
        Object normalized = com.chua.http.support.engine.HttpDataConverter.normalizeValue(value, type);
        if (type.isInstance(normalized)) {
            return type.cast(normalized);
        }
        throw new SQLException("无法把值 " + value + " (" + value.getClass().getSimpleName()
                + ") 转为 " + type.getName());
    }

    @Override
    public String getString(int columnIndex) throws SQLException {
        Object v = valueAt(columnIndex);
        return v == null ? null : String.valueOf(v);
    }

    @Override
    public String getString(String columnLabel) throws SQLException {
        Object v = valueAt(columnLabel);
        return v == null ? null : String.valueOf(v);
    }

    @Override
    public boolean getBoolean(int columnIndex) throws SQLException {
        return bool(valueAt(columnIndex));
    }

    @Override
    public boolean getBoolean(String columnLabel) throws SQLException {
        return bool(valueAt(columnLabel));
    }

    private boolean bool(Object v) throws SQLException {
        if (v == null) {
            return false;
        }
        if (v instanceof Boolean b) {
            return b;
        }
        if (v instanceof Number n) {
            return n.longValue() != 0L;
        }
        String s = String.valueOf(v).trim().toLowerCase(Locale.ROOT);
        if (s.equals("true") || s.equals("1") || s.equals("y") || s.equals("yes")) {
            return true;
        }
        if (s.equals("false") || s.equals("0") || s.equals("n") || s.equals("no")) {
            return false;
        }
        throw new SQLException("无法把值转为布尔: " + v);
    }

    @Override
    public byte getByte(int columnIndex) throws SQLException {
        Object v = valueAt(columnIndex);
        return v instanceof Number n ? n.byteValue() : (byte) parseLong(v, columnIndex);
    }

    @Override
    public byte getByte(String columnLabel) throws SQLException {
        Object v = valueAt(columnLabel);
        return v instanceof Number n ? n.byteValue() : (byte) parseLong(v, columnLabel);
    }

    @Override
    public short getShort(int columnIndex) throws SQLException {
        Object v = valueAt(columnIndex);
        return v instanceof Number n ? n.shortValue() : (short) parseLong(v, columnIndex);
    }

    @Override
    public short getShort(String columnLabel) throws SQLException {
        Object v = valueAt(columnLabel);
        return v instanceof Number n ? n.shortValue() : (short) parseLong(v, columnLabel);
    }

    @Override
    public int getInt(int columnIndex) throws SQLException {
        Object v = valueAt(columnIndex);
        return v == null ? 0 : ((Number) convert(v, Number.class)).intValue();
    }

    @Override
    public int getInt(String columnLabel) throws SQLException {
        Object v = valueAt(columnLabel);
        return v == null ? 0 : ((Number) convert(v, Number.class)).intValue();
    }

    @Override
    public long getLong(int columnIndex) throws SQLException {
        Object v = valueAt(columnIndex);
        return v == null ? 0L : ((Number) convert(v, Number.class)).longValue();
    }

    @Override
    public long getLong(String columnLabel) throws SQLException {
        Object v = valueAt(columnLabel);
        return v == null ? 0L : ((Number) convert(v, Number.class)).longValue();
    }

    @Override
    public float getFloat(int columnIndex) throws SQLException {
        Object v = valueAt(columnIndex);
        return v == null ? 0f : ((Number) convert(v, Number.class)).floatValue();
    }

    @Override
    public float getFloat(String columnLabel) throws SQLException {
        Object v = valueAt(columnLabel);
        return v == null ? 0f : ((Number) convert(v, Number.class)).floatValue();
    }

    @Override
    public double getDouble(int columnIndex) throws SQLException {
        Object v = valueAt(columnIndex);
        return v == null ? 0d : ((Number) convert(v, Number.class)).doubleValue();
    }

    @Override
    public double getDouble(String columnLabel) throws SQLException {
        Object v = valueAt(columnLabel);
        return v == null ? 0d : ((Number) convert(v, Number.class)).doubleValue();
    }

    @Override
    public BigDecimal getBigDecimal(int columnIndex) throws SQLException {
        Object v = valueAt(columnIndex);
        return v == null ? null : new BigDecimal(String.valueOf(v));
    }

    @Override
    public BigDecimal getBigDecimal(String columnLabel) throws SQLException {
        Object v = valueAt(columnLabel);
        return v == null ? null : new BigDecimal(String.valueOf(v));
    }

    @Override
    public BigDecimal getBigDecimal(int columnIndex, int scale) throws SQLException {
        return getBigDecimal(columnIndex);
    }

    @Override
    public BigDecimal getBigDecimal(String columnLabel, int scale) throws SQLException {
        return getBigDecimal(columnLabel);
    }

    @Override
    public byte[] getBytes(int columnIndex) throws SQLException {
        Object v = valueAt(columnIndex);
        if (v == null) {
            return null;
        }
        if (v instanceof byte[] b) {
            return b;
        }
        return String.valueOf(v).getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    @Override
    public byte[] getBytes(String columnLabel) throws SQLException {
        Object v = valueAt(columnLabel);
        if (v == null) {
            return null;
        }
        if (v instanceof byte[] b) {
            return b;
        }
        return String.valueOf(v).getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    @Override
    public Date getDate(int columnIndex) throws SQLException {
        return convert(valueAt(columnIndex), Date.class);
    }

    @Override
    public Date getDate(String columnLabel) throws SQLException {
        return convert(valueAt(columnLabel), Date.class);
    }

    @Override
    public Date getDate(int columnIndex, Calendar cal) throws SQLException {
        return getDate(columnIndex);
    }

    @Override
    public Date getDate(String columnLabel, Calendar cal) throws SQLException {
        return getDate(columnLabel);
    }

    @Override
    public Time getTime(int columnIndex) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集不支持 Time 独立取值，请用 Timestamp/String");
    }

    @Override
    public Time getTime(String columnLabel) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集不支持 Time 独立取值，请用 Timestamp/String");
    }

    @Override
    public Time getTime(int columnIndex, Calendar cal) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集不支持 Time 独立取值，请用 Timestamp/String");
    }

    @Override
    public Time getTime(String columnLabel, Calendar cal) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集不支持 Time 独立取值，请用 Timestamp/String");
    }

    @Override
    public Timestamp getTimestamp(int columnIndex) throws SQLException {
        return convert(valueAt(columnIndex), Timestamp.class);
    }

    @Override
    public Timestamp getTimestamp(String columnLabel) throws SQLException {
        return convert(valueAt(columnLabel), Timestamp.class);
    }

    @Override
    public Timestamp getTimestamp(int columnIndex, Calendar cal) throws SQLException {
        return getTimestamp(columnIndex);
    }

    @Override
    public Timestamp getTimestamp(String columnLabel, Calendar cal) throws SQLException {
        return getTimestamp(columnLabel);
    }

    @Override
    public InputStream getAsciiStream(int columnIndex) throws SQLException {
        String s = getString(columnIndex);
        return s == null ? null : new java.io.ByteArrayInputStream(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    @Override
    public InputStream getAsciiStream(String columnLabel) throws SQLException {
        String s = getString(columnLabel);
        return s == null ? null : new java.io.ByteArrayInputStream(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    @Override
    public InputStream getBinaryStream(int columnIndex) throws SQLException {
        byte[] b = getBytes(columnIndex);
        return b == null ? null : new java.io.ByteArrayInputStream(b);
    }

    @Override
    public InputStream getBinaryStream(String columnLabel) throws SQLException {
        byte[] b = getBytes(columnLabel);
        return b == null ? null : new java.io.ByteArrayInputStream(b);
    }

    @Override
    public Reader getCharacterStream(int columnIndex) throws SQLException {
        String s = getString(columnIndex);
        return s == null ? null : new java.io.StringReader(s);
    }

    @Override
    public Reader getCharacterStream(String columnLabel) throws SQLException {
        String s = getString(columnLabel);
        return s == null ? null : new java.io.StringReader(s);
    }

    @Override
    public InputStream getUnicodeStream(int columnIndex) throws SQLException {
        return getAsciiStream(columnIndex);
    }

    @Override
    public InputStream getUnicodeStream(String columnLabel) throws SQLException {
        return getAsciiStream(columnLabel);
    }

    @Override
    public String getNString(int columnIndex) throws SQLException {
        return getString(columnIndex);
    }

    @Override
    public String getNString(String columnLabel) throws SQLException {
        return getString(columnLabel);
    }

    @Override
    public Reader getNCharacterStream(int columnIndex) throws SQLException {
        return getCharacterStream(columnIndex);
    }

    @Override
    public Reader getNCharacterStream(String columnLabel) throws SQLException {
        return getCharacterStream(columnLabel);
    }

    @Override
    public NClob getNClob(int columnIndex) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集不支持 NClob");
    }

    @Override
    public NClob getNClob(String columnLabel) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集不支持 NClob");
    }

    @Override
    public Clob getClob(int columnIndex) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集不支持 Clob");
    }

    @Override
    public Clob getClob(String columnLabel) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集不支持 Clob");
    }

    @Override
    public Blob getBlob(int columnIndex) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集不支持 Blob");
    }

    @Override
    public Blob getBlob(String columnLabel) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集不支持 Blob");
    }

    @Override
    public Array getArray(int columnIndex) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集不支持 Array");
    }

    @Override
    public Array getArray(String columnLabel) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集不支持 Array");
    }

    @Override
    public Ref getRef(int columnIndex) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集不支持 Ref");
    }

    @Override
    public Ref getRef(String columnLabel) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集不支持 Ref");
    }

    @Override
    public RowId getRowId(int columnIndex) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集不支持 RowId");
    }

    @Override
    public RowId getRowId(String columnLabel) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集不支持 RowId");
    }

    @Override
    public SQLXML getSQLXML(int columnIndex) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集不支持 SQLXML");
    }

    @Override
    public SQLXML getSQLXML(String columnLabel) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集不支持 SQLXML");
    }

    @Override
    public URL getURL(int columnIndex) throws SQLException {
        String s = getString(columnIndex);
        if (s == null) {
            return null;
        }
        try {
            return java.net.URI.create(s).toURL();
        } catch (IllegalArgumentException | java.net.MalformedURLException e) {
            throw new SQLException("无法把值转为 URL: " + s, e);
        }
    }

    @Override
    public URL getURL(String columnLabel) throws SQLException {
        String s = getString(columnLabel);
        if (s == null) {
            return null;
        }
        try {
            return java.net.URI.create(s).toURL();
        } catch (IllegalArgumentException | java.net.MalformedURLException e) {
            throw new SQLException("无法把值转为 URL: " + s, e);
        }
    }

    @Override
    public boolean wasNull() throws SQLException {
        ensureOpen();
        return wasNull;
    }

    @Override
    public String getCursorName() throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集不支持命名游标");
    }

    @Override
    public ResultSetMetaData getMetaData() throws SQLException {
        ensureOpen();
        return new HttpResultSetMetaData(this, columns, rows, total);
    }

    @Override
    public SQLWarning getWarnings() {
        return null;
    }

    @Override
    public void clearWarnings() {
        // 无警告状态可清，保持幂等
    }

    @Override
    public Statement getStatement() throws SQLException {
        ensureOpen();
        return null;
    }

    @Override
    public int getFetchDirection() {
        return FETCH_FORWARD;
    }

    @Override
    public int getFetchSize() {
        return 0;
    }

    @Override
    public int getType() {
        return TYPE_FORWARD_ONLY;
    }

    @Override
    public int getConcurrency() {
        return CONCUR_READ_ONLY;
    }

    @Override
    public int getHoldability() {
        return HOLD_CURSORS_OVER_COMMIT;
    }

    @Override
    public void setFetchDirection(int direction) throws SQLException {
        if (direction != FETCH_FORWARD) {
            throw new SQLFeatureNotSupportedException("仅支持 FETCH_FORWARD");
        }
    }

    @Override
    public void setFetchSize(int rows) {
        // 传输是整包返回，fetchSize 仅记录无副作用
    }

    @Override
    public boolean rowUpdated() throws SQLException {
        ensureOpen();
        return false;
    }

    @Override
    public boolean rowInserted() throws SQLException {
        ensureOpen();
        return false;
    }

    @Override
    public boolean rowDeleted() throws SQLException {
        ensureOpen();
        return false;
    }

    @Override
    public void updateRow() throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void deleteRow() throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void refreshRow() throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集不支持 refreshRow");
    }

    @Override
    public void insertRow() throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void cancelRowUpdates() throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void moveToInsertRow() throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void moveToCurrentRow() throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public int findColumn(String columnLabel) throws SQLException {
        ensureOpen();
        if (columnLabel == null) {
            throw new SQLException("列名不能为 null");
        }
        for (int i = 0; i < columns.size(); i++) {
            if (columns.get(i).equals(columnLabel)
                    || columns.get(i).equalsIgnoreCase(columnLabel)) {
                return i + 1;
            }
        }
        throw new SQLException("列不存在: " + columnLabel + "（已有列: " + columns + "）");
    }

    @Override
    public void close() {
        closed = true;
    }

    @Override
    public boolean isClosed() {
        return closed;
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
        throw new SQLException("HttpResultSet 不支持解包为 " + iface);
    }

    @Override
    public void updateObject(int columnIndex, Object x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateObject(String columnLabel, Object x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateObject(int columnIndex, Object x, int sqlType) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateObject(String columnLabel, Object x, int sqlType) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateObject(int columnIndex, Object x, java.sql.SQLType sqlType) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateObject(String columnLabel, Object x, java.sql.SQLType sqlType) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateObject(int columnIndex, Object x, java.sql.SQLType sqlType, int scaleOrLength) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateObject(String columnLabel, Object x, java.sql.SQLType sqlType, int scaleOrLength) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateString(int columnIndex, String x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateString(String columnLabel, String x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateInt(int columnIndex, int x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateInt(String columnLabel, int x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateLong(int columnIndex, long x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateLong(String columnLabel, long x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateDouble(int columnIndex, double x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateDouble(String columnLabel, double x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateFloat(int columnIndex, float x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateFloat(String columnLabel, float x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateShort(int columnIndex, short x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateShort(String columnLabel, short x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateByte(int columnIndex, byte x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateByte(String columnLabel, byte x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateBoolean(int columnIndex, boolean x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateBoolean(String columnLabel, boolean x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateBytes(int columnIndex, byte[] x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateBytes(String columnLabel, byte[] x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateBigDecimal(int columnIndex, BigDecimal x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateBigDecimal(String columnLabel, BigDecimal x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateDate(int columnIndex, Date x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateDate(String columnLabel, Date x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateTime(int columnIndex, Time x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateTime(String columnLabel, Time x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateTimestamp(int columnIndex, Timestamp x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateTimestamp(String columnLabel, Timestamp x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateAsciiStream(int columnIndex, InputStream x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateAsciiStream(String columnLabel, InputStream x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateAsciiStream(int columnIndex, InputStream x, int length) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateAsciiStream(String columnLabel, InputStream x, int length) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateAsciiStream(int columnIndex, InputStream x, long length) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateAsciiStream(String columnLabel, InputStream x, long length) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateBinaryStream(int columnIndex, InputStream x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateBinaryStream(String columnLabel, InputStream x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateBinaryStream(int columnIndex, InputStream x, int length) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateBinaryStream(String columnLabel, InputStream x, int length) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateBinaryStream(int columnIndex, InputStream x, long length) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateBinaryStream(String columnLabel, InputStream x, long length) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateCharacterStream(int columnIndex, Reader x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateCharacterStream(String columnLabel, Reader x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateCharacterStream(int columnIndex, Reader x, int length) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateCharacterStream(String columnLabel, Reader x, int length) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateCharacterStream(int columnIndex, Reader x, long length) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateCharacterStream(String columnLabel, Reader x, long length) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateNString(int columnIndex, String x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateNString(String columnLabel, String x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateNCharacterStream(int columnIndex, Reader x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateNCharacterStream(String columnLabel, Reader x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateNCharacterStream(int columnIndex, Reader x, long length) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateNCharacterStream(String columnLabel, Reader x, long length) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateNClob(int columnIndex, NClob x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateNClob(String columnLabel, NClob x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateNClob(int columnIndex, Reader x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateNClob(String columnLabel, Reader x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateNClob(int columnIndex, Reader x, long length) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateNClob(String columnLabel, Reader x, long length) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateClob(int columnIndex, Clob x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateClob(String columnLabel, Clob x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateClob(int columnIndex, Reader x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateClob(String columnLabel, Reader x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateClob(int columnIndex, Reader x, long length) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateClob(String columnLabel, Reader x, long length) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateBlob(int columnIndex, Blob x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateBlob(String columnLabel, Blob x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateBlob(int columnIndex, InputStream x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateBlob(String columnLabel, InputStream x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateBlob(int columnIndex, InputStream x, long length) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateBlob(String columnLabel, InputStream x, long length) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateNull(int columnIndex) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateNull(String columnLabel) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateRowId(int columnIndex, RowId x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateRowId(String columnLabel, RowId x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateArray(int columnIndex, Array x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateArray(String columnLabel, Array x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateRef(int columnIndex, Ref x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateRef(String columnLabel, Ref x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateSQLXML(int columnIndex, SQLXML x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    @Override
    public void updateSQLXML(String columnLabel, SQLXML x) throws SQLException {
        throw new SQLFeatureNotSupportedException("HTTP 结果集只读");
    }

    private long parseLong(Object v, Object ref) throws SQLException {
        if (v == null) {
            return 0L;
        }
        if (v instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(v));
        } catch (NumberFormatException e) {
            throw new SQLException("无法把值转为整数: " + v + " (" + ref + ")");
        }
    }

    /** 已解析的总行数（协议 total 或行数）。 */
    public long total() {
        return total;
    }

    /** 列名（有序，只读）。 */
    public List<String> columns() {
        return List.copyOf(columns);
    }
}
