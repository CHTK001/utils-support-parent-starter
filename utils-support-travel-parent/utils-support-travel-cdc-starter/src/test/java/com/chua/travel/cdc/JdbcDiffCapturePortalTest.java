package com.chua.travel.cdc;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.travel.model.TimeRawQuery;
import com.chua.travel.model.TimeRawRecord;
import com.chua.travel.spi.CaptureConfig;
import com.chua.travel.spi.TimeRawEngine;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * JDBC 轮询比对捕获的门户测试：真实 H2 库 + 真实轮询，不 mock。
 *
 * <p>验证首轮基线、INSERT/UPDATE/DELETE 的捕获与前后像、停止后不再产事件。</p>
 */
class JdbcDiffCapturePortalTest {

    /**
     * 建库并建表。
     *
     * @param url   连接串
     * @param table 表名
     */
    private void createTable(String url, String table) throws Exception {
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE IF NOT EXISTS " + table
                    + " (id INT PRIMARY KEY, name VARCHAR(64))");
        }
    }

    /**
     * 执行一条 DML。
     *
     * @param url 连接串
     * @param sql SQL
     */
    private void execute(String url, String sql) throws Exception {
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    /**
     * 轮询等待条件成立。
     *
     * @param condition 条件
     * @param timeoutMs 超时毫秒
     * @return 成立返回 true
     */
    private boolean await(BooleanSupplier condition, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            try {
                Thread.sleep(100L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return condition.getAsBoolean();
    }

    /**
     * 首轮基线 + 增删改捕获。
     */
    @Test
    void capturesInsertUpdateAndDeleteAgainstRealDatabase() throws Exception {
        String url = "jdbc:h2:mem:travel_diff_test;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE";
        createTable(url, "demo_items");
        execute(url, "MERGE INTO demo_items (id, name) KEY(id) VALUES (1, 'a')");

        TimeRawEngine engine = ServiceProvider.of(TimeRawEngine.class).getNewExtension("memory");
        JdbcDiffCapture capture = new JdbcDiffCapture();
        Set<String> tables = new LinkedHashSet<>();
        tables.add("demo_items");
        CaptureConfig config = new CaptureConfig(url, "sa", "", tables, "", 0L,
                Map.of("pk-columns", "id", "interval-ms", "200", "emit-initial", "true"));
        capture.start(config, engine::append);

        assertTrue(await(() -> engine.count(TimeRawQuery.ofTable("", "demo_items")) >= 1, 5_000L),
                "首轮必须产出一条 INSERT（emit-initial=true）");

        execute(url, "UPDATE demo_items SET name = 'b' WHERE id = 1");
        execute(url, "MERGE INTO demo_items (id, name) KEY(id) VALUES (2, 'c')");
        assertTrue(await(() -> engine.count(TimeRawQuery.all()) >= 3, 5_000L),
                "更新与新增合计应再产出两条事件");
        assertTrue(await(() -> engine.read(TimeRawQuery.ofTable("", "demo_items")).rows().stream()
                        .anyMatch(record -> record.isUpdate()
                                && "b".equals(record.after().get("name"))
                                && "a".equals(record.before().get("name"))), 2_000L),
                "UPDATE 事件必须带修改前后像");

        execute(url, "DELETE FROM demo_items WHERE id = 2");
        assertTrue(await(() -> engine.read(TimeRawQuery.ofTable("", "demo_items")).rows().stream()
                        .anyMatch(record -> record.isDelete() && record.before() != null
                                && Integer.valueOf(2).equals(((Number) record.before().get("id")).intValue())), 5_000L),
                "DELETE 事件必须带被删行的整行前像");

        capture.stop();
        int before = (int) engine.count(TimeRawQuery.all());
        execute(url, "MERGE INTO demo_items (id, name) KEY(id) VALUES (3, 'late')");
        Thread.sleep(700L);
        assertEquals(before, (int) engine.count(TimeRawQuery.all()), "停止后不得再产事件");
        assertTrue(capture.position() != null && !capture.position().isBlank(), "运行过必须有位点");
    }
}
