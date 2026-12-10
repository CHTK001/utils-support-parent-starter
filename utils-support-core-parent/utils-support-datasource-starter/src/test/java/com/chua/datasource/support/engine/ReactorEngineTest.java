package com.chua.datasource.support.engine;

import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ReactorEngine} 门户测试：用真实 H2 内存库自证响应式读写。
 *
 * <p>门户口径：调用方只经 {@link ReactorEngine#create(String)} 取实现，用
 * {@code query/execute/batch/count/exists/queryPage/queryOne/queryValue} 使用；
 * 断言落在「业务结果」而不是内部 R2DBC/JDBC 分支。</p>
 *
 * <p><b>只走 JDBC 回退链路的原因</b>：仓库内唯一可用的 r2dbc-h2 是 0.9.1（面向 H2 1.4），
 * 与仓库 H2 2.x 字节码不兼容，会抛 {@code NoSuchMethodError: Session.prepareCommand}。
 * 引擎对 JDBC URL 有「R2DBC 建不起来就回落纯 JDBC」的正式分支，因此这里显式不在
 * classpath 放 r2dbc-h2，验证的正是这条回退链路；R2DBC 原生链路属未实测。</p>
 *
 * <p>所有用例共享一个引擎实例与一个库（SPI 取用可能返回共享实例，close 后不可复用），
 * 各用例用不同的表名隔离。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class ReactorEngineTest {

    /**
     * 共享引擎（懒加载，避免 SPI 实例被前一用例 close 后失效）。
     */
    private static JdbcReactorEngine engine;

    /**
     * 取共享引擎，首次调用时建 H2 内存库。
     *
     * @return 引擎
     */
    private static synchronized JdbcReactorEngine engine() {
        if (engine == null) {
            engine = (JdbcReactorEngine) ReactorEngine.create("jdbc");
            assertNotNull(engine, "jdbc 实现必须已注册");
            engine.addDataSource("default",
                    "jdbc:h2:mem:reactor_engine_test;DB_CLOSE_DELAY=-1;MODE=MySQL", "sa", "");
        }
        return engine;
    }

    /**
     * 建表并写入两行。
     *
     * @param table 表名（每用例唯一）
     * @return 引擎
     */
    private static JdbcReactorEngine tableWithRows(String table) {
        JdbcReactorEngine e = engine();
        assertEquals(0, e.execute("create table " + table
                + " (id bigint primary key, name varchar(32))").block());
        assertEquals(1, e.execute("insert into " + table + " (id, name) values (?, ?)", 1, "张三").block());
        assertEquals(1, e.execute("insert into " + table + " (id, name) values (?, ?)", 2, "李四").block());
        return e;
    }

    /**
     * 注册表：jdbc 与 memory 实现可按名取到，未知类型返回 null。
     */
    @Test
    void createResolvesLocalImplementations() {
        assertNotNull(ReactorEngine.create("jdbc"));
        assertNotNull(ReactorEngine.create("memory"));
        assertNull(ReactorEngine.create("no-such-engine"));
        assertNull(ReactorEngine.create(""));
    }

    /**
     * 未配置数据源时必须是可诊断的错误信号（Flux.error），而不是空结果或 NPE。
     */
    @Test
    void queryWithoutDataSourceFailsExplicitly() {
        // create("jdbc") 返回的是 SPI 共享实例（已被前面的用例配置过数据源），
        // 这里直接构造一个未配置的实例来验证「缺数据源」的契约
        ReactorEngine fresh = new JdbcReactorEngine();
        Flux<Map<String, Object>> flux = fresh.query("select 1 from dual");
        IllegalStateException error = assertThrows(IllegalStateException.class, flux::blockLast,
                "未配置数据源必须报错");
        assertTrue(error.getMessage().contains("数据源"), "错误信息必须指明数据源: " + error.getMessage());
    }

    /**
     * 原生读写：建表、写入、按序读回。
     */
    @Test
    void nativeQueryAndExecuteRoundTrip() {
        JdbcReactorEngine e = tableWithRows("t_react_crud");

        List<Map<String, Object>> rows = e.query("select id, name from t_react_crud order by id")
                .collectList().block();
        assertNotNull(rows);
        assertEquals(2, rows.size());
        assertEquals("张三", String.valueOf(rows.get(0).get("NAME")));
        assertEquals("李四", String.valueOf(rows.get(1).get("NAME")));

        for (Map<String, Object> row : rows) {
            assertFalse(row.containsValue(null), "行内不得出现 null 列值: " + row);
        }
    }

    /**
     * 类型化查询：POJO 与 Map 两种行类型都必须可用（Map 曾因实例化为 null 抛 Reactor NPE）。
     */
    @Test
    void typedQuerySupportsPojoAndMap() {
        JdbcReactorEngine e = tableWithRows("t_react_typed");

        List<Row> pojos = e.query("select name from t_react_typed order by id", Row.class)
                .collectList().block();
        assertNotNull(pojos);
        assertEquals(2, pojos.size());
        assertEquals("张三", pojos.get(0).getName());

        List<Map> maps = e.query("select id, name from t_react_typed order by id", Map.class)
                .collectList().block();
        assertNotNull(maps);
        assertEquals(2, maps.size(), "Map 行类型必须逐行返回，而不是发 null 触发 NPE");
        assertEquals("李四", String.valueOf(maps.get(1).get("NAME")));

        Row one = e.queryOne("select name from t_react_typed where id = ?", Row.class, 1).block();
        assertNotNull(one);
        assertEquals("张三", one.getName());

        Map oneMap = e.queryOne("select name from t_react_typed where id = ?", Map.class, 1).block();
        assertNotNull(oneMap, "queryOne(Map.class) 必须返回映射而不是 NPE");
        assertEquals("张三", String.valueOf(oneMap.get("NAME")));
    }

    /**
     * 标量与存在性：queryValue / count / exists 的语义与同步引擎对齐。
     */
    @Test
    void scalarHelpersFollowSyncSemantics() {
        JdbcReactorEngine e = tableWithRows("t_react_scalar");

        assertEquals("李四", e.queryValue("select name from t_react_scalar where id = ?", 2).block());
        assertEquals(2L, e.count("select count(*) from t_react_scalar").block(),
                "count 必须取 COUNT 查询的首行首列");
        assertTrue(Boolean.TRUE.equals(e.exists("select 1 from t_react_scalar where id = ?", 1).block()));
        assertFalse(Boolean.TRUE.equals(e.exists("select 1 from t_react_scalar where id = ?", 99).block()));

        assertNull(e.queryValue("select name from t_react_scalar where id = ?", 99).block(),
                "无结果必须是 Mono.empty（block 得 null）而不是报错");
        assertNull(e.queryOne("select name from t_react_scalar where id = ?", Row.class, 99).block());
    }

    /**
     * 分页与批量：page 只取本页、batch 逐条返回影响行数。
     */
    @Test
    void pageAndBatchWork() {
        JdbcReactorEngine e = tableWithRows("t_react_page");

        List<Map<String, Object>> page1 = e.queryPage("select id, name from t_react_page order by id", 1, 1)
                .collectList().block();
        assertNotNull(page1);
        assertEquals(1, page1.size(), "每页 1 条时第 1 页必须只返回 1 条");
        assertEquals("张三", String.valueOf(page1.get(0).get("NAME")));

        List<Map<String, Object>> page2 = e.queryPage("select id, name from t_react_page order by id", 2, 1)
                .collectList().block();
        assertNotNull(page2);
        assertEquals(1, page2.size());
        assertEquals("李四", String.valueOf(page2.get(0).get("NAME")));

        List<Integer> affected = e.batch("insert into t_react_page (id, name) values (?, ?)",
                List.of(new Object[]{3, "王五"}, new Object[]{4, "赵六"})).collectList().block();
        assertNotNull(affected);
        assertEquals(List.of(1, 1), affected, "批量写入必须逐条返回影响行数");
        assertEquals(4L, e.count("select count(*) from t_react_page").block());
    }

    /**
     * 类型化查询的边界：不可实例化的接口必须显式报错，而不是发 null。
     */
    @Test
    void nonInstantiableRowTypeFailsExplicitly() {
        JdbcReactorEngine e = tableWithRows("t_react_edge");

        Mono<List<Runnable>> flux = e.query("select id from t_react_edge", Runnable.class).collectList();
        Throwable failure = assertThrows(Throwable.class, flux::block,
                "接口行类型必须显式失败");
        String message = String.valueOf(failure.getMessage());
        assertTrue(message.contains("Runnable") || message.contains("无法实例化"),
                "失败信息必须指明无法实例化的类型: " + message);
    }

    /**
     * 测试用行对象。
     */
    public static final class Row {

        /**
         * 名称列。
         */
        private String name;

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }
    }
}
