package com.chua.datalake.support.cdc.capture;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.datalake.support.cdc.MysqlCdcListener;
import lombok.extern.slf4j.Slf4j;

import java.io.Serializable;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * MySQL / MariaDB 的被动采集器实现：复用 {@link MysqlCdcListener} 读 binlog。
 *
 * <p>本类只做两件事：把上层给的行列顺序翻成「有列名的行像」，以及把 binlog 位点
 * 归一化成 {@code binlog文件名:位点} 字符串。写库、批大小、窗口停止条件都留在业务侧。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi(value = CdcCapture.SPI_NAME, order = 100)
public class MysqlCdcCapture implements CdcCapture {

    /**
     * 接管的产品名关键字。
     */
    private static final List<String> PRODUCT_KEYS = List.of("mysql", "mariadb", "tidb");

    @Override
    public String name() {
        return "mysql";
    }

    @Override
    public boolean supports(String databaseProduct) {
        if (databaseProduct == null || databaseProduct.isBlank()) {
            return false;
        }
        String normalized = databaseProduct.trim().toLowerCase(Locale.ROOT);
        for (String key : PRODUCT_KEYS) {
            if (normalized.contains(key)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public CdcCaptureSession open(CdcCaptureSpec spec) {
        return new MysqlSession(spec);
    }

    /**
     * 读取 binlog 当前位点（{@code 文件名:位点}）。
     *
     * <p>MySQL 8.4 起 {@code SHOW MASTER STATUS} 更名为 {@code SHOW BINARY LOG STATUS}，两个都试。</p>
     */
    @Override
    public String readPosition(Connection connection) throws SQLException {
        SQLException last = null;
        for (String sql : new String[]{"SHOW MASTER STATUS", "SHOW BINARY LOG STATUS"}) {
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery(sql)) {
                if (rs.next()) {
                    String file = rs.getString(1);
                    long position = rs.getLong(2);
                    if (file != null && !file.isBlank()) {
                        return file + ":" + position;
                    }
                }
            } catch (SQLException e) {
                last = e;
            }
        }
        throw new SQLException("无法读取源库 binlog 位点（SHOW MASTER STATUS），请确认账号具备 REPLICATION 权限", last);
    }

    /**
     * 从 JDBC URL 解析主机与端口。
     *
     * @param url JDBC URL
     * @return [host, port]
     */
    private static String[] hostPort(String url) {
        String value = url == null ? "" : url.trim();
        int scheme = value.indexOf("://");
        String rest = scheme >= 0 ? value.substring(scheme + 3) : value;
        int slash = rest.indexOf('/');
        String authority = slash >= 0 ? rest.substring(0, slash) : rest;
        int at = authority.lastIndexOf('@');
        if (at >= 0) {
            authority = authority.substring(at + 1);
        }
        int question = authority.indexOf('?');
        if (question >= 0) {
            authority = authority.substring(0, question);
        }
        if (authority.startsWith("[")) {
            int close = authority.indexOf(']');
            String host = close > 0 ? authority.substring(1, close) : "127.0.0.1";
            String port = close > 0 && authority.length() > close + 2
                    ? authority.substring(close + 2) : "3306";
            return new String[]{host, port};
        }
        int colon = authority.lastIndexOf(':');
        if (colon > 0) {
            return new String[]{authority.substring(0, colon), authority.substring(colon + 1)};
        }
        return new String[]{authority.isEmpty() ? "127.0.0.1" : authority, "3306"};
    }

    /**
     * 从位点串解析文件名与位点。
     *
     * @param value 位点串
     * @return [文件名, 位点]；格式不合法返回 null
     */
    private static String[] splitPosition(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        int idx = value.lastIndexOf(':');
        if (idx <= 0 || idx == value.length() - 1) {
            return null;
        }
        return new String[]{value.substring(0, idx), value.substring(idx + 1)};
    }

    /**
     * MySQL 捕获会话：包装 {@link MysqlCdcListener}，把行数组翻成有列名的行像。
     */
    private static final class MysqlSession implements CdcCaptureSession {

        /**
         * 启动参数。
         */
        private final CdcCaptureSpec spec;

        /**
         * 底层 binlog 监听器（start 时创建）。
         */
        private MysqlCdcListener listener;

        /**
         * 当前位点（事件成功投递后更新）。
         */
        private volatile String position;

        /**
         * 构造会话。
         *
         * @param spec 启动参数
         */
        private MysqlSession(CdcCaptureSpec spec) {
            this.spec = spec;
            this.position = spec.startPosition();
        }

        @Override
        public void start() throws Exception {
            String[] hostPort = hostPort(spec.jdbcUrl());
            String[] start = splitPosition(spec.startPosition());
            int serverId = spec.serverId() > 0 ? spec.serverId() : 1000;
            MysqlCdcListener.Builder builder = MysqlCdcListener.builder()
                    .host(hostPort[0])
                    .port(Integer.parseInt(hostPort[1]))
                    .username(spec.username())
                    .password(spec.password())
                    .serverId(serverId)
                    .tableFilter(spec.tableRef())
                    .connectTimeout(spec.connectTimeoutMillis() <= 0 ? 10000L : spec.connectTimeoutMillis())
                    .eventConsumer(this::onEvent);
            if (start != null) {
                try {
                    builder.resumeFrom(start[0], Long.parseLong(start[1]));
                } catch (NumberFormatException e) {
                    log.warn("[cdc-capture] 位点不是数字，改为从服务端当前位置开始: {}", spec.startPosition());
                }
            }
            MysqlCdcListener built = builder
                    .checkpoint((file, pos) -> {
                        position = file + ":" + pos;
                        if (spec.checkpointHandler() != null) {
                            spec.checkpointHandler().accept(position);
                        }
                    })
                    .build();
            built.start();
            listener = built;
        }

        /**
         * 把监听器的行事件归一化成 {@link CdcChangeEvent}。
         *
         * @param event 原始事件
         */
        private void onEvent(Map<String, Object> event) {
            String op = String.valueOf(event.get("_cdc_op"));
            String database = event.get("_cdc_db") == null ? spec.database() : String.valueOf(event.get("_cdc_db"));
            String table = event.get("_cdc_table") == null ? spec.table() : String.valueOf(event.get("_cdc_table"));
            CdcChangeEvent normalized;
            switch (op) {
                case "INSERT" -> normalized = new CdcChangeEvent(CdcChangeEvent.OP_INSERT, database, table,
                        null, row(event.get("row")));
                case "UPDATE" -> normalized = new CdcChangeEvent(CdcChangeEvent.OP_UPDATE, database, table,
                        row(event.get("before")), row(event.get("after")));
                case "DELETE" -> normalized = new CdcChangeEvent(CdcChangeEvent.OP_DELETE, database, table,
                        row(event.get("row")), null);
                default -> {
                    log.warn("[cdc-capture] 无法识别的变更类型，已跳过: {}", op);
                    return;
                }
            }
            spec.eventHandler().accept(normalized);
        }

        /**
         * 行数组 → 列名映射。
         *
         * @param image binlog 行像
         * @return 列名 → 值；行像为空返回 null
         */
        private Map<String, Object> row(Object image) {
            if (!(image instanceof Serializable[] values)) {
                return null;
            }
            List<String> columns = spec.columns();
            if (values.length != columns.size()) {
                // 行像按表定义列数给出；对不上说明源表结构在执行期间变了，按列名猜会写错列
                throw new IllegalStateException("binlog 行像列数（" + values.length + "）与源表当前列数（"
                        + columns.size() + "）不一致，请重新执行以刷新表结构");
            }
            Map<String, Object> row = new LinkedHashMap<>(Math.max(8, columns.size() * 2));
            for (int i = 0; i < columns.size(); i++) {
                row.put(columns.get(i), values[i]);
            }
            return row;
        }

        @Override
        public boolean isRunning() {
            return listener != null && listener.isRunning();
        }

        @Override
        public String currentPosition() {
            return position;
        }

        @Override
        public void close() {
            MysqlCdcListener current = listener;
            listener = null;
            if (current != null) {
                try {
                    current.stop();
                } catch (Exception e) {
                    log.warn("[cdc-capture] 停止 MySQL binlog 监听失败: {}", e.getMessage());
                }
            }
        }
    }
}
