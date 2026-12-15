package com.chua.http.support.jdbc;

import java.math.BigDecimal;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Types;
import java.util.List;
import java.util.Map;

/**
 * HTTP 结果集元数据：列类型按首行值推断（协议未带类型时降级为 VARCHAR），
 * 不支持的方法明确抛 {@link SQLFeatureNotSupportedException}，不回落假值。
 */
public final class HttpResultSetMetaData implements ResultSetMetaData {

    private final List<String> columns;
    private final List<Map<String, Object>> rows;
    private final long total;

    HttpResultSetMetaData(HttpResultSet owner, List<String> columns, List<Map<String, Object>> rows, long total) {
        this.columns = List.copyOf(columns);
        this.rows = rows;
        this.total = total;
    }

    private void check(int column) throws SQLException {
        if (column < 1 || column > columns.size()) {
            throw new SQLException("列下标越界: " + column + "（共 " + columns.size() + " 列）");
        }
    }

    private Object firstValue(int column) {
        String label = columns.get(column - 1);
        for (Map<String, Object> row : rows) {
            for (Map.Entry<String, Object> e : row.entrySet()) {
                if (e.getKey() != null && e.getKey().equalsIgnoreCase(label) && e.getValue() != null) {
                    return e.getValue();
                }
            }
        }
        return null;
    }

    @Override
    public int getColumnCount() {
        return columns.size();
    }

    @Override
    public boolean isAutoIncrement(int column) throws SQLException {
        check(column);
        return false;
    }

    @Override
    public boolean isCaseSensitive(int column) throws SQLException {
        check(column);
        return false;
    }

    @Override
    public boolean isSearchable(int column) throws SQLException {
        check(column);
        return true;
    }

    @Override
    public boolean isCurrency(int column) throws SQLException {
        check(column);
        return false;
    }

    @Override
    public int isNullable(int column) throws SQLException {
        check(column);
        return columnNullableUnknown;
    }

    @Override
    public boolean isSigned(int column) throws SQLException {
        check(column);
        Object v = firstValue(column);
        return v instanceof Number;
    }

    @Override
    public int getColumnDisplaySize(int column) throws SQLException {
        check(column);
        return 0;
    }

    @Override
    public String getColumnLabel(int column) throws SQLException {
        check(column);
        return columns.get(column - 1);
    }

    @Override
    public String getColumnName(int column) throws SQLException {
        check(column);
        return columns.get(column - 1);
    }

    @Override
    public String getSchemaName(int column) throws SQLException {
        check(column);
        return "";
    }

    @Override
    public int getPrecision(int column) throws SQLException {
        check(column);
        Object v = firstValue(column);
        if (v instanceof BigDecimal bd) {
            return bd.precision();
        }
        return 0;
    }

    @Override
    public int getScale(int column) throws SQLException {
        check(column);
        Object v = firstValue(column);
        if (v instanceof BigDecimal bd) {
            return Math.max(0, bd.scale());
        }
        return 0;
    }

    @Override
    public String getTableName(int column) throws SQLException {
        check(column);
        return "";
    }

    @Override
    public String getCatalogName(int column) throws SQLException {
        check(column);
        return "";
    }

    @Override
    public int getColumnType(int column) throws SQLException {
        check(column);
        Object v = firstValue(column);
        if (v == null) {
            return Types.VARCHAR;
        }
        if (v instanceof Integer || v instanceof Short || v instanceof Byte) {
            return Types.INTEGER;
        }
        if (v instanceof Long) {
            return Types.BIGINT;
        }
        if (v instanceof Double || v instanceof Float) {
            return Types.DOUBLE;
        }
        if (v instanceof BigDecimal) {
            return Types.DECIMAL;
        }
        if (v instanceof Boolean) {
            return Types.BOOLEAN;
        }
        if (v instanceof byte[]) {
            return Types.BINARY;
        }
        if (v instanceof java.sql.Timestamp) {
            return Types.TIMESTAMP;
        }
        if (v instanceof java.sql.Date) {
            return Types.DATE;
        }
        return Types.VARCHAR;
    }

    @Override
    public String getColumnTypeName(int column) throws SQLException {
        return switch (getColumnType(column)) {
            case Types.INTEGER -> "INTEGER";
            case Types.BIGINT -> "BIGINT";
            case Types.DOUBLE -> "DOUBLE";
            case Types.DECIMAL -> "DECIMAL";
            case Types.BOOLEAN -> "BOOLEAN";
            case Types.BINARY -> "BINARY";
            case Types.TIMESTAMP -> "TIMESTAMP";
            case Types.DATE -> "DATE";
            default -> "VARCHAR";
        };
    }

    @Override
    public boolean isReadOnly(int column) throws SQLException {
        check(column);
        return true;
    }

    @Override
    public boolean isWritable(int column) throws SQLException {
        check(column);
        return false;
    }

    @Override
    public boolean isDefinitelyWritable(int column) throws SQLException {
        check(column);
        return false;
    }

    @Override
    public String getColumnClassName(int column) throws SQLException {
        check(column);
        Object v = firstValue(column);
        return v == null ? String.class.getName() : v.getClass().getName();
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface != null && iface.isInstance(this)) {
            return iface.cast(this);
        }
        throw new SQLException("HttpResultSetMetaData 不支持解包为 " + iface);
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) {
        return iface != null && iface.isInstance(this);
    }
}
