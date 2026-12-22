package com.chua.sqlserver.support.meta;

import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.lang.datasource.meta.MetaData;
import com.chua.common.support.lang.datasource.meta.MetaProcedure;
import com.chua.common.support.lang.datasource.meta.model.ProcedureDef;
import com.chua.common.support.lang.datasource.meta.model.ProcedureParamDef;
import com.chua.common.support.reflection.ReflectUtils;
import com.chua.sqlserver.support.engine.SqlServerEngine;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.lang.reflect.InvocationHandler;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * SQL Server 存储过程元数据门户测试。
 *
 * <p>
 * 测试只通过 {@code engine.meta().procedure()} 入口调用实现，不直接实例化
 * {@link SqlServerMetaProcedure}。离线用例使用受控 JDBC 数据源记录实际发送的 SQL，
 * 用于验证名字校验、空过程体拒绝、方括号转义和 {@code GO} 拒绝；这些用例始终执行，
 * 不依赖网络或 SQL Server 实例。
 * </p>
 *
 * <p>
 * 真实链路用例需要系统属性 {@code sqlserver.test.host}、{@code sqlserver.test.port}、
 * {@code sqlserver.test.database}、{@code sqlserver.test.user} 与
 * {@code sqlserver.test.password}，缺少任意一项时通过 JUnit {@code assumeTrue} 跳过。
 * 真实链路会创建唯一命名的测试过程，验证目录读取、定义体读取、参数与返回值语义，
 * 调用后删除过程；清理失败不会覆盖首个失败原因。
 * </p>
 *
 * @author CH
 * @since 4.0.0.52
 */
class SqlServerMetaProcedurePortalTest {

    /**
     * 离线：非法过程名和多余限定层级必须在发送 SQL 前被拒绝。
     */
    @Test
    void invalidProcedureNameIsRejectedOffline() {
        PortalFixture fixture = PortalFixture.offline();
        try {
            MetaProcedure procedure = fixture.engine.meta().procedure();
            assertThrows(IllegalArgumentException.class, () -> procedure.create(null),
                    "null 过程名必须拒绝");
            assertThrows(IllegalArgumentException.class, () -> procedure.create("   "),
                    "纯空白过程名必须拒绝");
            assertThrows(IllegalArgumentException.class, () -> procedure.create("bad\nname"),
                    "含控制字符的过程名必须拒绝");
            assertThrows(IllegalArgumentException.class, () -> procedure.create("db.dbo.sp_name"),
                    "SQL Server 过程名最多允许 schema.name 一层限定");
            assertThrows(IllegalArgumentException.class, () -> procedure.create("dbo."),
                    "模式分隔符后缺少过程名必须拒绝");
            assertEquals(0, fixture.recorder.preparedSql.size(),
                    "名字校验必须发生在取连接和准备语句之前");
        } finally {
            fixture.close();
        }
    }

    /**
     * 离线：空过程体和包含 sqlcmd {@code GO} 的过程体必须拒绝。
     */
    @Test
    void emptyBodyAndBatchSeparatorAreRejectedOffline() {
        PortalFixture fixture = PortalFixture.offline();
        try {
            MetaProcedure procedure = fixture.engine.meta().procedure();
            assertThrows(IllegalStateException.class, () -> procedure.create("sp_offline_empty").body("")
                    .execute(), "空白过程体必须拒绝");
            assertThrows(IllegalStateException.class, () -> procedure.create("sp_offline_empty").body("   \n\t")
                    .execute(), "仅包含空白的多行过程体必须拒绝");
            assertThrows(IllegalArgumentException.class,
                    () -> procedure.create("sp_offline_go").body("SELECT 1;\n  GO 2 -- batch\nSELECT 2;")
                            .execute(),
                    "独占一行的 sqlcmd GO 批处理分隔符必须拒绝");
            assertEquals(0, fixture.recorder.preparedSql.size(),
                    "过程体边界校验必须发生在 JDBC 语句准备之前");
        } finally {
            fixture.close();
        }
    }

    /**
     * 离线：其中含 {@code ]} 的恶意名字必须整体被方括号包住，内部 {@code ]} 加倍。
     *
     * <p>夹具模拟建过程成功后回读为空，因此 {@code execute()} 返回 {@code null}；
     * 断言重点在发送出去的 CREATE PROCEDURE 文本与参数绑定，而不是伪造服务器端响应。</p>
     */
    @Test
    void identifierQuotingEscapesClosingBracketOffline() {
        PortalFixture fixture = PortalFixture.offline();
        try {
            String schema = "report]; DROP TABLE audit;--";
            String name = "sp]; DELETE FROM users;--";
            ProcedureDef result = fixture.engine.meta().procedure().create(schema + "." + name)
                    .in("@value", "INT")
                    .body("SELECT 1;")
                    .execute();

            assertNull(result, "夹具没有目录行时应返回 null，不能伪造过程定义");
            assertEquals(List.of(
                            "SELECT DB_NAME() AS procedure_catalog, s.name AS procedure_schema,"
                                    + " p.name AS procedure_name, m.definition AS procedure_body"
                                    + " FROM sys.procedures p"
                                    + " INNER JOIN sys.schemas s ON s.schema_id = p.schema_id"
                                    + " LEFT JOIN sys.sql_modules m ON m.object_id = p.object_id"
                                    + " WHERE s.name = COALESCE(?, SCHEMA_NAME()) AND p.name = ?"
                                    + " ORDER BY s.name, p.name"),
                    fixture.recorder.preparedSql,
                    "主档为空时应提前返回，不再发起参数查询");
            assertEquals(1, fixture.recorder.rawSql.size(),
                    "建过程 DDL 必须通过普通 Statement 原样发送一次");
            String ddl = fixture.recorder.rawSql.get(0);
            assertTrue(ddl.startsWith("CREATE PROCEDURE "),
                    "建过程语句必须以 CREATE PROCEDURE 开头");
            assertTrue(ddl.contains("[report]]; DROP TABLE audit;--].[sp]]; DELETE FROM users;--]"),
                    "模式名和过程名必须整体引用，内部 ] 必须加倍");
            assertTrue(ddl.contains("@value INT"), "参数名与类型必须生成标准 T-SQL 声明");
            assertTrue(ddl.endsWith("AS\nSELECT 1;"), "过程体必须原样追加在 AS 之后");

            assertTrue(fixture.engine.meta().procedure().drop(schema + "." + name),
                    "删除 DDL 执行成功时必须返回 true");
            assertEquals("DROP PROCEDURE [report]]; DROP TABLE audit;--].[sp]]; DELETE FROM users;--]",
                    fixture.recorder.rawSql.get(1), "删除语句必须严格使用 DROP PROCEDURE [schema].[name]");
        } finally {
            fixture.close();
        }
    }

    /**
     * 离线：目录返回参数时，参数只应从门户模型读取，并排除 parameter_id=0。
     */
    @Test
    void parameterZeroIsExcludedOffline() {
        PortalFixture fixture = PortalFixture.offline();
        fixture.recorder.nextRoutine = "acc_proc";
        fixture.recorder.nextParameters = List.of(
                new Object[]{0, "@return_value", "int", 4, 10, 0, true},
                new Object[]{1, "@value", "nvarchar", 200, 0, 0, false},
                new Object[]{2, "@result", "decimal", 9, 18, 4, true});
        try {
            ProcedureDef definition = fixture.engine.meta().procedure().get("dbo.acc_proc");
            assertNotNull(definition, "目录返回过程时必须生成定义");
            assertEquals("acc_proc", definition.getName());
            assertEquals("dbo", definition.getSchema());
            assertEquals("T-SQL", definition.getLanguage());
            List<ProcedureParamDef> params = definition.getParams();
            assertEquals(2, params.size(), "parameter_id=0 的返回值占位必须被排除");
            assertEquals("value", params.get(0).getName(), "参数名应去掉 @ 前缀");
            assertEquals("nvarchar(100)", params.get(0).getType(),
                    "NVARCHAR 的 max_length 是字节数，应除以 2");
            assertEquals("IN", params.get(0).getDirection());
            assertEquals(1, params.get(0).getPosition());
            assertEquals("result", params.get(1).getName());
            assertEquals("decimal(18,4)", params.get(1).getType());
            assertEquals("INOUT", params.get(1).getDirection(),
                    "SQL Server OUTPUT 参数可携带输入值，门户应归一为 INOUT");
        } finally {
            fixture.close();
        }
    }

    /**
     * 真实链路：创建、读取、调用并删除存储过程。
     *
     * <p>该系统属性门控保证普通离线构建只执行确定性用例；真实用例不 mock 产品实现，
     * 也不伪造定义体。若当前账号没有 {@code VIEW DEFINITION} 权限，定义体为 {@code null}
     * 是允许结果，其余目录元数据与调用结果仍须验证。</p>
     */
    @Test
    void procedureLifecycleOnRealSqlServer() {
        String host = System.getProperty("sqlserver.test.host");
        String port = System.getProperty("sqlserver.test.port");
        String database = System.getProperty("sqlserver.test.database");
        String user = System.getProperty("sqlserver.test.user");
        String password = System.getProperty("sqlserver.test.password");
        assumeTrue(host != null && port != null && database != null && user != null && password != null,
                "未提供 sqlserver.test.host/port/database/user/password 系统属性，跳过真实链路");

        String procedureName = "acc_meta_" + Long.toHexString(System.nanoTime());
        ProcedureConnectedEngine engine = new ProcedureConnectedEngine();
        engine.addDataSource("default", host, Integer.parseInt(port), database, user, password);
        MetaProcedure procedure = engine.meta().procedure();
        try {
            assertNotNull(procedure, "SQL Server meta().procedure() 不得为 null");

            ProcedureDef created = procedure.create(procedureName)
                    .in("@value", "INT")
                    .body("SELECT @value AS input_value, @value * 2 AS doubled;")
                    .execute();
            assertNotNull(created, "建过程完成后必须能从系统目录读回定义");
            assertEquals(procedureName, created.getName());
            assertNotNull(created.getSchema(), "未显式指定模式时必须读回当前默认模式");
            assertFalse(created.getSchema().isBlank(), "默认模式名不能是空白");
            assertEquals("T-SQL", created.getLanguage());
            if (created.getBody() != null) {
                assertTrue(created.getBody().contains("@value * 2"), "具备 VIEW DEFINITION 时定义体必须真实可读");
            }

            ProcedureDef reread = procedure.get(procedureName);
            assertNotNull(reread, "get 必须能读到刚创建的过程");
            assertEquals(1, reread.getParams().size(), "输入参数必须出现在目录中");
            assertEquals("value", reread.getParams().get(0).getName());
            assertEquals("IN", reread.getParams().get(0).getDirection());

            List<Map<String, Object>> rows = procedure.call(procedureName, 21);
            assertEquals(1, rows.size(), "测试过程应返回一行可读取结果");
            assertTrue(rows.get(0).containsValue(21), "测试过程必须返回输入值");
            assertTrue(rows.get(0).containsValue(42), "测试过程必须返回计算结果");

            assertTrue(procedure.drop(procedureName), "删除测试过程必须成功");
            assertNull(procedure.get(procedureName), "删除后 get 必须返回 null");
        } finally {
            try {
                if (procedure.get(procedureName) != null) {
                    procedure.drop(procedureName);
                }
            } catch (RuntimeException ignored) {
                // 收尾失败不覆盖原始断言结果
            }
            engine.close();
        }
    }

    /**
     * 门户夹具：把 SQL Server 元数据入口接到记录型 JDBC 数据源。
     *
     * <p>生产入口 {@code SqlServerMetaData.procedure()} 的接线由主任务随后完成，本测试
     * 通过一个只存在于测试代码中的 {@link MetaData} 适配器保持门户口径；引擎本身仍是真实
     * {@link SqlServerEngine}，SQL 执行同样经过真实 JDBC 接口。</p>
     */
    private static final class PortalFixture {

        /**
         * 真实 SQL Server 引擎。
         */
        private final ProcedureConnectedEngine engine;

        /**
         * 记录型 JDBC 数据源。
         */
        private final RecordingDataSource recorder;

        /**
         * 构造夹具。
         *
         * @param engine   引擎
         * @param recorder 记录型数据源
         */
        private PortalFixture(ProcedureConnectedEngine engine, RecordingDataSource recorder) {
            this.engine = engine;
            this.recorder = recorder;
        }

        /**
         * 构造离线夹具。
         *
         * @return 夹具
         */
        static PortalFixture offline() {
            RecordingDataSource recorder = new RecordingDataSource();
            ProcedureConnectedEngine engine = new ProcedureConnectedEngine();
            engine.addDataSource("default", new TestingEngineDataSource(recorder));
            return new PortalFixture(engine, recorder);
        }

        /**
         * 关闭引擎。
         */
        void close() {
            try {
                engine.close();
            } catch (RuntimeException ignored) {
                // 测试资源关闭失败不应掩盖断言结论
            }
        }
    }

    /**
     * 测试专用引擎包装：覆盖 {@code meta()}，提供真实门户入口。
     *
     * <p>该类不进入生产代码；它只是让测试可以在主任务完成
     * {@code SqlServerMetaData.procedure()} 接线前仍通过 {@code engine.meta().procedure()}
     * 访问新实现，避免测试直接 new 产品实现。</p>
     */
    private static final class ProcedureConnectedEngine extends SqlServerEngine {

        /**
         * 测试元数据入口。
         */
        private final MetaData metadata;

        /**
         * 构造包装器。
         */
        ProcedureConnectedEngine() {
            this.metadata = new SqlServerMetaData(this);
        }

        /**
         * 返回测试门户元数据入口。
         *
         * @return 已接入过程实现的元数据入口
         */
        @Override
        public MetaData meta() {
            return metadata;
        }
    }

    /**
     * 测试专用的受控元数据入口。
     *
     * <p>继承 SQL Server 元数据实现只为满足 {@code AbstractMetaProcedure} 的入口类型；
     * 所有未使用方法保持父类的显式不支持语义。</p>
     */
    private static final class SqlServerMetaData extends com.chua.sqlserver.support.meta.SqlServerMetaData {

        /**
         * 构造入口。
         *
         * @param engine 引擎
         */
        SqlServerMetaData(Engine engine) {
            super(engine);
        }

        /**
         * 构建不带过程名上下文的过程门户。
         *
         * @return 过程门户
         */
        @Override
        public MetaProcedure procedure() {
            return new SqlServerMetaProcedureTestAccess(this, getEngine());
        }

        /**
         * 构建带过程名上下文的过程门户。
         *
         * @param procedureName 过程名
         * @return 过程门户
         */
        @Override
        public MetaProcedure procedure(String procedureName) {
            return new SqlServerMetaProcedureTestAccess(this, getEngine(), procedureName);
        }
    }

    /**
     * 传给真实实现的测试入口，仅改变构造可见性限制。
     */
    private static final class SqlServerMetaProcedureTestAccess extends SqlServerMetaProcedure {

        /**
         * 构造无过程名上下文。
         *
         * @param metaData 元数据入口
         * @param engine   引擎
         */
        SqlServerMetaProcedureTestAccess(com.chua.datasource.support.meta.AbstractMetaData metaData,
                                         Engine engine) {
            super(metaData, engine);
        }

        /**
         * 构造带过程名上下文。
         *
         * @param metaData     元数据入口
         * @param engine       引擎
         * @param procedureName 过程名
         */
        SqlServerMetaProcedureTestAccess(com.chua.datasource.support.meta.AbstractMetaData metaData,
                                         Engine engine, String procedureName) {
            super(metaData, engine, procedureName);
        }
    }

    /**
     * 测试用 EngineDataSource，底层对象是记录型 JDBC 数据源。
     */
    private static final class TestingEngineDataSource implements EngineDataSource<DataSource> {

        /**
         * 记录型数据源。
         */
        private final DataSource dataSource;

        /**
         * 构造数据源包装。
         *
         * @param dataSource 记录型数据源
         */
        TestingEngineDataSource(DataSource dataSource) {
            this.dataSource = dataSource;
        }

        /**
         * 返回测试数据源名称。
         *
         * @return 固定名称 {@code default}
         */
        @Override
        public String name() {
            return "default";
        }

        /**
         * 返回记录型 JDBC 数据源。
         *
         * @return 记录型数据源
         */
        @Override
        public DataSource getSource() {
            return dataSource;
        }

        /**
         * 拒绝运行期替换测试数据源。
         *
         * @param source 新数据源
         * @return 本方法不会正常返回
         */
        @Override
        public EngineDataSource<DataSource> setSource(Object source) {
            throw new UnsupportedOperationException("测试数据源不支持替换");
        }

        /**
         * 返回 SQL Server 方言。
         *
         * @return SQL Server 方言
         */
        @Override
        public com.chua.common.support.lang.datasource.dialect.Dialect getDialect() {
            return com.chua.common.support.lang.datasource.dialect.Dialect.require("sqlserver");
        }

        /**
         * 忽略方言替换请求。
         *
         * @param dialect 新方言
         * @return 当前数据源包装
         */
        @Override
        public EngineDataSource<DataSource> setDialect(
                com.chua.common.support.lang.datasource.dialect.Dialect dialect) {
            return this;
        }

        /**
         * 返回离线测试 URL。
         *
         * @return 离线 SQL Server JDBC URL
         */
        @Override
        public String url() {
            return "jdbc:sqlserver://offline;databaseName=offline";
        }

        /**
         * 返回离线用户名。
         *
         * @return 离线用户名
         */
        @Override
        public String username() {
            return "offline";
        }

        /**
         * 返回离线口令。
         *
         * @return 空口令
         */
        @Override
        public String password() {
            return "";
        }
    }

    /**
     * 记录 SQL 与模拟系统目录结果的数据源。
     */
    private static final class RecordingDataSource implements DataSource {

        /**
         * 预编译查询 SQL 顺序记录。
         */
        private final List<String> preparedSql = new ArrayList<>();

        /**
         * 普通 Statement 原样执行 SQL 顺序记录。
         */
        private final List<String> rawSql = new ArrayList<>();

        /**
         * 预编译语句绑定参数。
         */
        private final List<Object> boundArguments = new ArrayList<>();

        /**
         * 下一个主档查询可返回的过程名。
         */
        private String nextRoutine;

        /**
         * 下一个参数查询返回的元组。
         */
        private List<Object[]> nextParameters = Collections.emptyList();

        @Override
        public Connection getConnection() {
            return proxy(Connection.class, (proxy, method, args) -> switch (method.getName()) {
                case "prepareStatement" -> prepareStatement((String) args[0]);
                case "createStatement" -> createStatement();
                case "getMetaData" -> databaseMetaData();
                case "close" -> null;
                case "isClosed" -> false;
                case "toString" -> "RecordingConnection";
                default -> defaultValue(method.getReturnType());
            });
        }

        /**
         * 构造预编译语句代理。
         *
         * @param sql SQL
         * @return 代理
         */
        private PreparedStatement prepareStatement(String sql) {
            preparedSql.add(sql);
            ResultSet results = resultSetFor(sql);
            return proxy(PreparedStatement.class, (proxy, method, args) -> switch (method.getName()) {
                case "setNull" -> {
                    boundArguments.add(null);
                    yield null;
                }
                case "setObject" -> {
                    boundArguments.add(args[1]);
                    yield null;
                }
                case "executeQuery" -> results;
                case "execute" -> results != null;
                case "getResultSet" -> results;
                case "close" -> null;
                case "toString" -> "RecordingPreparedStatement[" + sql + "]";
                default -> defaultValue(method.getReturnType());
            });
        }

        /**
         * 构造普通 Statement 代理。
         *
         * @return 代理
         */
        private Statement createStatement() {
            return proxy(Statement.class, (proxy, method, args) -> switch (method.getName()) {
                case "execute" -> {
                    rawSql.add((String) args[0]);
                    yield true;
                }
                case "close" -> null;
                case "toString" -> "RecordingStatement";
                default -> defaultValue(method.getReturnType());
            });
        }

        /**
         * 根据 SQL 类型选择目录结果集。
         *
         * @param sql 预编译 SQL
         * @return 结果集；普通 DDL 不会走到这里
         */
        private ResultSet resultSetFor(String sql) {
            if (sql.contains("COALESCE(?, SCHEMA_NAME()) AS schema_name")) {
                return schemaResultSet("dbo");
            }
            if (sql.contains("prm.parameter_id")) {
                return procedureResultSet(false);
            }
            if (sql.contains("m.definition")) {
                return procedureResultSet(true);
            }
            return schemaResultSet("dbo");
        }

        /**
         * 生成模式解析结果集。
         *
         * @param schema 模式名
         * @return 结果集代理
         */
        private ResultSet schemaResultSet(String schema) {
            return resultSet(Collections.singletonList(Map.of("schema_name", schema)));
        }

        /**
         * 生成过程主档或参数结果集。
         *
         * @param main 是否为主档查询
         * @return 结果集代理
         */
        private ResultSet procedureResultSet(boolean main) {
            if (nextRoutine == null) {
                return resultSet(Collections.emptyList());
            }
            if (main) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("procedure_catalog", "acc_meta_db");
                row.put("procedure_schema", "dbo");
                row.put("procedure_name", nextRoutine);
                row.put("procedure_body", "SET @result = @value;");
                return resultSet(List.of(row));
            }
            List<Map<String, Object>> rows = new ArrayList<>();
            for (Object[] values : nextParameters) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("procedure_catalog", "acc_meta_db");
                row.put("procedure_schema", "dbo");
                row.put("procedure_name", nextRoutine);
                row.put("parameter_id", values[0]);
                row.put("parameter_name", values[1]);
                row.put("type_name", values[2]);
                row.put("is_user_defined", false);
                row.put("type_schema", "sys");
                row.put("type_max_length", values[3]);
                row.put("type_precision", values[4]);
                row.put("type_scale", values[5]);
                row.put("is_output", values[6]);
                rows.add(row);
            }
            return resultSet(rows);
        }

        /**
         * 构造结果集代理。
         *
         * @param rows 行列表
         * @return 结果集代理
         */
        private ResultSet resultSet(List<Map<String, Object>> rows) {
            int[] cursor = {-1};
            ResultSetMetaData metadata = resultSetMetaData(rows);
            return proxy(ResultSet.class, (proxy, method, args) -> switch (method.getName()) {
                case "next" -> {
                    cursor[0]++;
                    yield cursor[0] < rows.size();
                }
                case "getString" -> stringValue(rows, cursor[0], (String) args[0]);
                case "getInt" -> intValue(rows, cursor[0], (String) args[0]);
                case "getBoolean" -> booleanValue(rows, cursor[0], (String) args[0]);
                case "getObject" -> objectValue(rows, cursor[0], args[0]);
                case "wasNull" -> false;
                case "getMetaData" -> metadata;
                case "close" -> null;
                case "toString" -> "RecordingResultSet";
                default -> defaultValue(method.getReturnType());
            });
        }

        /**
         * 构造结果集元数据代理。
         *
         * @param rows 行列表
         * @return 元数据代理
         */
        private ResultSetMetaData resultSetMetaData(List<Map<String, Object>> rows) {
            List<String> labels = rows.isEmpty()
                    ? List.of() : new ArrayList<>(rows.get(0).keySet());
            return proxy(ResultSetMetaData.class, (proxy, method, args) -> switch (method.getName()) {
                case "getColumnCount" -> labels.size();
                case "getColumnLabel", "getColumnName" -> labels.get((Integer) args[0] - 1);
                default -> defaultValue(method.getReturnType());
            });
        }

        /**
         * 构造数据库元数据代理。
         *
         * @return 元数据代理
         */
        private DatabaseMetaData databaseMetaData() {
            return proxy(DatabaseMetaData.class, (proxy, method, args) ->
                    defaultValue(method.getReturnType()));
        }

        /**
         * 读取字符串列，列名不区分数据库返回的大小写。
         *
         * @param rows   行列表
         * @param cursor 当前游标
         * @param label  列标签
         * @return 字符串值
         */
        private static String stringValue(List<Map<String, Object>> rows, int cursor, String label) {
            Object value = lookup(rows, cursor, label);
            return value == null ? null : String.valueOf(value);
        }

        /**
         * 读取整数列。
         *
         * @param rows   行列表
         * @param cursor 当前游标
         * @param label  列标签
         * @return 整数值；空值返回 0
         */
        private static int intValue(List<Map<String, Object>> rows, int cursor, String label) {
            Object value = lookup(rows, cursor, label);
            return value instanceof Number number ? number.intValue() : 0;
        }

        /**
         * 读取布尔列。
         *
         * @param rows   行列表
         * @param cursor 当前游标
         * @param label  列标签
         * @return 布尔值
         */
        private static boolean booleanValue(List<Map<String, Object>> rows, int cursor, String label) {
            Object value = lookup(rows, cursor, label);
            return value instanceof Boolean bool ? bool
                    : value instanceof Number number && number.intValue() != 0;
        }

        /**
         * 按列标签或序号读取对象。
         *
         * @param rows   行列表
         * @param cursor 当前游标
         * @param key    列标签或列号
         * @return 列值
         */
        private static Object objectValue(List<Map<String, Object>> rows, int cursor, Object key) {
            if (key instanceof Integer index && !rows.isEmpty()) {
                return new ArrayList<>(rows.get(cursor).values()).get(index - 1);
            }
            return lookup(rows, cursor, String.valueOf(key));
        }

        /**
         * 不区分大小写地查找列。
         *
         * @param rows   行列表
         * @param cursor 当前游标
         * @param label  列标签
         * @return 列值
         */
        private static Object lookup(List<Map<String, Object>> rows, int cursor, String label) {
            if (cursor < 0 || cursor >= rows.size()) {
                return null;
            }
            Map<String, Object> row = rows.get(cursor);
            for (Map.Entry<String, Object> entry : row.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(label)) {
                    return entry.getValue();
                }
            }
            return null;
        }

        /**
         * 为 JDBC 接口方法生成默认返回。
         *
         * @param type 返回类型
         * @return 默认值
         */
        private static Object defaultValue(Class<?> type) {
            if (!type.isPrimitive() || type == void.class) {
                return null;
            }
            if (type == boolean.class) {
                return false;
            }
            if (type == char.class) {
                return '\0';
            }
            if (type == byte.class) {
                return (byte) 0;
            }
            if (type == short.class) {
                return (short) 0;
            }
            if (type == int.class) {
                return 0;
            }
            if (type == long.class) {
                return 0L;
            }
            if (type == float.class) {
                return 0F;
            }
            if (type == double.class) {
                return 0D;
            }
            return null;
        }

        @Override
        public Connection getConnection(String username, String password) {
            return getConnection();
        }

        @Override
        public PrintWriter getLogWriter() {
            return null;
        }

        @Override
        public void setLogWriter(PrintWriter out) {
        }

        @Override
        public void setLoginTimeout(int seconds) {
        }

        @Override
        public int getLoginTimeout() {
            return 0;
        }

        @Override
        public Logger getParentLogger() throws SQLFeatureNotSupportedException {
            return Logger.getAnonymousLogger();
        }

        @Override
        public <T> T unwrap(Class<T> iface) throws SQLException {
            if (iface.isInstance(this)) {
                return iface.cast(this);
            }
            throw new SQLException("不支持 unwrap: " + iface.getName());
        }

        @Override
        public boolean isWrapperFor(Class<?> iface) {
            return iface.isInstance(this);
        }
    }

    /**
     * 生成 JDBC 接口代理。
     *
     * @param type    接口
     * @param handler 调用处理器
     * @param <T>     接口类型
     * @return 代理实例
     */
    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return ReflectUtils.newProxy(type.getClassLoader(), new Class<?>[]{type}, handler);
    }
}
