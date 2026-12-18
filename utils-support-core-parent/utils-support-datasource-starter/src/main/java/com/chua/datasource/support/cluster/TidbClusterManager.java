package com.chua.datasource.support.cluster;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.datasource.support.user.DataSourceAware;
import lombok.extern.slf4j.Slf4j;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * TiDB 的 {@link ClusterManager} 实现（SPI 别名 {@code tidb}）。
 *
 * <p>拓扑来自 {@code information_schema.cluster_info}（TiDB 4.0+）：一行一个实例，
 * {@code TYPE} 是 tidb/tikv/pd/tiflash；任务来自 {@code information_schema.ddl_jobs}
 * （TiDB 的 DDL 是异步排队执行的，这是它唯一的「后台任务队列」）。</p>
 *
 * <p>显式操作只开放 {@code cancel-ddl}（{@code ADMIN CANCEL DDL JOBS <id>}）：扩缩容、调度标签、
 * 放置策略这类操作需要改集群配置，属运维平台职责，不在只读驱动里做。</p>
 *
 * <p>连不上或不是 TiDB（没有 {@code cluster_info}）时返回空拓扑 + 原因，不抛裸异常。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("tidb")
public class TidbClusterManager implements ClusterManager, DataSourceAware {

    /** 动作：取消一个 DDL 任务。 */
    public static final String ACTION_CANCEL_DDL = "cancel-ddl";

    /** 数据源（由 {@code JdbcEngine#resolveManager} 注入）。 */
    private volatile DataSource dataSource;

    @Override
    public void setDataSource(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public String type() {
        return "tidb";
    }

    @Override
    public Topology topology() {
        try (Connection conn = connection();
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT TYPE, INSTANCE, STATUS_ADDRESS, VERSION, START_TIME "
                     + "FROM information_schema.cluster_info")) {
            List<Node> nodes = new ArrayList<>();
            while (rs.next()) {
                String type = rs.getString("TYPE");
                String instance = rs.getString("INSTANCE");
                String statusAddress = rs.getString("STATUS_ADDRESS");
                Map<String, String> attributes = new LinkedHashMap<>();
                attributes.put("version", safe(rs.getString("VERSION")));
                attributes.put("startTime", safe(rs.getString("START_TIME")));
                attributes.put("statusAddress", safe(statusAddress));
                String state = statusAddress == null || statusAddress.isBlank() ? "unknown" : "up";
                nodes.add(new Node(instance, type == null ? "" : type.toLowerCase(Locale.ROOT),
                        instance, state, attributes));
            }
            return new Topology("tidb", "tidb", nodes, "");
        } catch (Exception e) {
            return Topology.empty("读取 information_schema.cluster_info 失败：" + e.getMessage()
                    + "（TiDB 4.0+ 才有该视图；单机连库请用普通数据源页面）");
        }
    }

    @Override
    public List<Task> tasks() {
        try (Connection conn = connection();
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT ID, DB_NAME, TABLE_NAME, JOB_TYPE, STATE, ROW_COUNT "
                     + "FROM information_schema.ddl_jobs ORDER BY ID DESC LIMIT 50")) {
            List<Task> tasks = new ArrayList<>();
            while (rs.next()) {
                String db = safe(rs.getString("DB_NAME"));
                String table = safe(rs.getString("TABLE_NAME"));
                String rowCount = safe(String.valueOf(rs.getObject("ROW_COUNT")));
                tasks.add(new Task(String.valueOf(rs.getObject("ID")),
                        safe(rs.getString("JOB_TYPE")),
                        safe(rs.getString("STATE")),
                        "",
                        (db + "." + table) + (rowCount.isEmpty() || "null".equals(rowCount)
                                ? "" : "，影响行数 " + rowCount)));
            }
            return tasks;
        } catch (Exception e) {
            log.debug("[tidb-cluster] 读取 ddl_jobs 失败: {}", e.getMessage());
            return List.of();
        }
    }

    @Override
    public Map<String, Action> actions() {
        Map<String, Action> actions = new LinkedHashMap<>();
        actions.put(ACTION_CANCEL_DDL, new Action(ACTION_CANCEL_DDL,
                "取消一个仍在排队/运行的 DDL 任务（ADMIN CANCEL DDL JOBS）",
                Map.of("jobId", "ddl_jobs.ID，必须是数字"), true));
        return actions;
    }

    @Override
    public Result execute(Command command) {
        if (command == null || command.action() == null) {
            return Result.fail("动作不能为空");
        }
        if (!ACTION_CANCEL_DDL.equals(command.action())) {
            return Result.fail("不支持的操作: " + command.action() + "，已支持: " + actions().keySet());
        }
        String jobId = command.param("jobId");
        if (jobId == null || jobId.isBlank() || !jobId.trim().chars().allMatch(Character::isDigit)) {
            return Result.fail("参数 jobId 必须是数字（来自 ddl_jobs.ID）");
        }
        String sql = "ADMIN CANCEL DDL JOBS " + jobId.trim();
        try (Connection conn = connection(); Statement st = conn.createStatement()) {
            st.execute(sql);
            return Result.ok("已提交取消 DDL 任务 " + jobId.trim(), Map.of("jobId", jobId.trim()));
        } catch (SQLException e) {
            return Result.fail("取消 DDL 任务失败: " + e.getMessage());
        }
    }

    /**
     * 取连接。
     *
     * @return 连接
     * @throws SQLException 未注入数据源或建连失败
     */
    private Connection connection() throws SQLException {
        DataSource current = dataSource;
        if (current == null) {
            throw new SQLException("未注入数据源，无法访问 TiDB 集群");
        }
        return current.getConnection();
    }

    /**
     * 空值归一。
     *
     * @param value 值
     * @return 非 null 文本
     */
    private static String safe(String value) {
        return value == null ? "" : value;
    }
}
