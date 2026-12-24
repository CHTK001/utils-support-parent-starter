模块：utils-support-http-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datasource-parent/utils-support-http-starter｜构建：pom.xml｜最后更新：2026-12-24

## 1. 模块说明

- 一句话定位：HTTP 数据源适配模块：`HttpEngine` 门面 + `java.sql.Driver` 适配，内部用自研 SQL-over-HTTP 协议实现 ORM 语义。
- 依赖方向：上游（本模块依赖 `utils-support-common-starter` 契约与 HTTP 客户端门面 `HttpClient`/`HttpClientFactory`（SPI 选执行器）、`utils-support-datasource-starter` 的 `AbstractEngine` 基类（provided））；下游（宿主装配后经 `Engine.create("http")` 或 `DriverManager` 使用）。
- 边界：归属本模块的是 HTTP 传输、采集、响应解析、参数解析与格式转换；不归属任何具体业务表规则、渠道规则或上层业务持久化（见规则.md R1/R2）。
- 装配入口：SPI 索引 `META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine` 登记 `http`；JDBC 入口 `META-INF/services/java.sql.Driver` 登记 `HttpDriver`。
- 协作契约（与相邻模块）：复用 `Engine`/`SqlExecutor`/`Dialect` 契约；对端 SQL-over-HTTP 网关由本模块定义信封，服务端参考实现在测试网关。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| `Engine.create("http")` 门面（Lambda 查询/计数/分页/插入/更新/删除/批量） | 支持 | `HttpEnginePortalTest`（Lambda 查询、分页、insert/batch、错误透传）；`mvn -o test -Dtest=HttpEnginePortalTest` 11/11 |
| 原生 SQL（查询/更新/分页/计数/存在性/批量）经 `SqlExecutor` | 支持 | `HttpEnginePortalTest.threeEnginesSameBattery` 与 `jdbcAndHttpWriteRoundTrip` |
| `java.sql.Driver` 双形态（`http://...` 与 `jdbc:http://...`） | 支持 | `HttpEnginePortalTest.driverBothUrlForms`、`driverManagerAndDataSource`；`META-INF/services/java.sql.Driver` |
| URL 参数解析（`user/password/timeout`、库名与凭据优先级） | 支持 | `HttpEnginePortalTest.httpUrlFormsApplyCredentialsAndRejectNonHttpSchemes`（URL/显式凭据透传、http 与 jdbc:http 形态、库名、非 http 地址与缺 host 拒绝） |
| 五层分工（`HttpDataParamterParser` 解析入参、`HttpDataCollector` 采集、`HttpDataTransfer` 传输、`HttpDataParser` 解析响应、`HttpDataConverter` 格式/实体转换） | 支持 | 内部实现测试已并入门户：`HttpEnginePortalTest` 14/14 覆盖 URL/凭据/库名、信封变体（ReturnResult/数组行/缺列补齐/null 列与参数）、错误状态与错误码、类型/实体转换、批量与受影响行数；`HttpDataTransferCollectorTest` 7/7 覆盖真实网关 query/update/batch 往返、认证头、重试口径、关闭拒发与 `/meta`；模块合计 30，与 surefire 30 相等 |
| 传输底层走 `utils-support-common-starter` 的 `HttpClient` 门面（`HttpClientExecutor` SPI 选 jdk/okhttp/httpclient5/httpclient4） | 支持 | `HttpDataTransfer` 已改 `HttpClientFactory.getClient()` + `ClientRequest/ClientResponse`，模块内 `java.net.http` 引用归零（仅 javadoc 提及）；传输层测试 7/7 走该门面仍全绿 |
| `HttpEngine` 天气预报示例（把远端天气服务当 SQL-over-HTTP 数据源） | 支持 | `HttpEngineWeatherTest` 4/4：按城市取两天预报、当天最冷城市、`count` 统计零下天数、`like`/`between` 过滤；真实网关 + H2 执行真实 SQL，不访问外网 |
| 注解驱动对象映射（与 JDBC 共用 `EntityFieldMapper`） | 支持 | `@TableName`（utils/MyBatis-Plus）定表名、`@TableId`/`@TableField("col")` 定列名、`@TableField(exist=false)`/`@ColumnIgnore` 排除字段；`HttpEntityMappingTest` 5/5（查询、插入、忽略字段、无注解实体回落名称匹配、`resolveTableName`） |
| 元数据（`getTables/getColumns/getPrimaryKeys` 走 `INFORMATION_SCHEMA` 下推） | 支持 | `HttpDatabaseMetaData.queryMeta`（服务端 H2 兼容）；占用型元数据（外键/索引/存储过程）明确抛 `SQLFeatureNotSupportedException` |
| 事务（`setAutoCommit(false)` 累积写、`commit/rollback`） | 降级 | `HttpConnection` 客户端累积（关自动提交时写先入队，`commit` 时刷网关）；无服务端单连接事务绑定 |
| CallableStatement / 生成键 / Savepoint / 大对象 | 不支持 | `HttpConnection/HttpStatement/HttpResultSet` 明确抛 `SQLFeatureNotSupportedException`（原因：协议不支持） |
| 对端网关服务端实现 | 不支持 | 本模块只定义协议与客户端；测试网关（`HttpTestGateway`，H2 后端）仅供门户测试，不随制品发布 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| `com.chua.common.support.lang.datasource.engine.Engine` | `http`（规范化大写 `HTTP`） | `com.chua.http.support.engine.HttpEngine` | utils-support-http-starter | 支持 | 索引 `META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine`；`HttpEnginePortalTest.spiDiscovery` |
| `java.sql.Driver`（JDK SPI，非本仓 ServiceProvider） | — | `com.chua.http.support.jdbc.HttpDriver` | utils-support-http-starter | 支持 | `META-INF/services/java.sql.Driver`；`HttpEnginePortalTest.driverManagerAndDataSource` 经 `DriverManager` 取连接 |

## 4. 任务：已完成

- ~~内部实现测试并入门户并删除（HttpDataParamterParserTest / HttpDataParserTest / HttpDataConverterTest）~~（2026-12-24，证据：`mvn -o -f utils-support-parent-starter/pom.xml -pl utils-support-datasource-parent/utils-support-http-starter clean test -Dmaven.test.skip=false -DskipTests=false` → Tests run: 30, Failures: 0, Errors: 0, Skipped: 0（`HttpEnginePortalTest` 14 + `HttpDataTransferCollectorTest` 7 + `HttpEngineWeatherTest` 4 + `HttpEntityMappingTest` 5），与 `@Test` 30 一致；编码 BOM=0 / U+FFFD=0）
- ~~README 建设：线缆协议/地址形态/五层分工/JDBC 事务口径/11 项门户测试逐项说明~~（2026-12-15，证据：README.md 与 `HttpEngine`/`HttpDataTransfer`/`HttpDataParser`/`HttpConnection`/`HttpEnginePortalTest` 源码逐项核对；编码 BOM=0/FFFD=0）

- ~~新增 HTTP driver 全功能实现（五层分工 + HttpEngine 门面 + java.sql.Driver 双形态）并完成三引擎同电池对照~~（2026-12-15，证据：`mvn -o clean compile` EXIT=0；门户测试 `HttpEnginePortalTest` 11 run / 0 fail / 0 error / 0 skipped，`@Test` 11 个三者相等；编码 FILES=21 BOM=0 NOT_UTF8=0 REPLACEMENT_CHAR=0；跨模块持久层引用 grep=0）
- ~~P3C 逐文件深度审查修复 http-starter 大括号与反射门户~~（2026-12-15，证据：HttpDataConverter 25 处、HttpDataParamterParser/HttpDataParser 各 1 处单语句补大括号，字段 `setAccessible(true)` 改 `ReflectUtils.setAccessibleAccessible`，编码 BOM=0/UTF8=OK/FFFD=0；三个文件 class 均已落盘（08:54:13–08:54:14）且新于源码，退出码以命令回传为准）
- ~~P3C 逐文件深度审查修复 HttpTestGateway 经典池工厂~~（2026-12-15，证据：`Executors.newFixedThreadPool(4, ...)` 改显式 `ThreadPoolExecutor(4, 4, 0L, LinkedBlockingQueue, 同一 http-test-gateway 工厂)`，编码 BOM=0/UTF8=OK/FFFD=0；`mvn -o -q test-compile -DskipTests` EXIT=0）
- ~~五层逐层 JUnit 补齐（用户要求：采集/传输/解析/参数解析/格式转换各写测试）~~（2026-12-16，证据：`mvn -o clean test -pl utils-support-datasource-parent/utils-support-http-starter -Dmaven.test.skip=false -DskipTests=false` **MVN_EXIT=0**，`Tests run: 52, Failures: 0, Errors: 0, Skipped: 0`；`@Test` 41（四层）+ 11（门户）= 52，与 surefire 相等；编码 FILES=6 BOM=0 NOT_UTF8=0 REPLACEMENT_CHAR=0）
- ~~修复实体映射下划线列名失效~~（2026-12-16，证据：`toEntityMapsSnakeCaseColumns` 先前 `user_id` 映射恒 null；`HttpDataConverter.findField` 驼峰结果再小写后命中字段索引，修后 11/11 通过）
- ~~修复宽松 JSON 把 HTML 错误页当空结果的静默失败~~（2026-12-16，证据：`parseQuery("<html>…")` 原返回 0 行；`HttpDataParser` 增「信封首字符必须是 `{`」与「解析结果必须是对象」两道闸，非法体抛 `INVALID_JSON` / `INVALID_ENVELOPE`；`HttpDataParserTest` 13/13）
- ~~传输层改用 common-starter 的 `HttpClient`（SPI 选执行器）~~（2026-12-16，证据：`HttpDataTransfer` 换 `HttpClientFactory.getClient()` + `ClientRequest/ClientResponse`，`java.net.http` 引用归零；门面自身重试关掉（`setMaxRetries(0)`）以免与本层「查询 2 次 / 写 1 次」双重重试；`HttpDataTransferCollectorTest` 7/7 全绿）
- ~~新增 `HttpEngine` 天气预报 JUnit 示例~~（2026-12-16，证据：`HttpEngineWeatherTest` 4/4，真实网关 + H2 执行 `forecast` 表的按城市取预报 / 当天最冷 / `count` 零下天数 / `like+between` 过滤；模块合计 `Tests run: 56, Failures: 0, Errors: 0, Skipped: 0`，`MVN_EXIT=0`）
- ~~注解驱动对象映射（`@TableName`/`@TableId`/`@TableField`/`@ColumnIgnore`，与 JDBC 同一份规则）~~（2026-12-16，证据：`HttpDataConverter.toEntity` 字段解析改走 `EntityFieldMapper.fieldFor`、`AbstractEngine.resolveTableName/entityRow` 注解优先；`HttpEntityMappingTest` 5/5；模块合计 `Tests run: 61, Failures: 0, Errors: 0, Skipped: 0`）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 生产对端网关未随制品发布（原因：本模块只定义协议与客户端，测试网关 `HttpTestGateway` 仅测试用；前置：对端按 `{columns,rows,total,affectedRows,batchResults,error}` 信封自建，或另行立项提供官方服务端）
- 服务端单连接事务未支持（现状为客户端累积 + `commit` 刷网关；原因：协议未定义事务句柄；前置：协议加事务端点后再补，不得用客户端回滚冒充服务端回滚）

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`HttpEngine`（`@Spi("http")`，继承 `AbstractEngine`）、`HttpDataParamterParser`（URL/SQL 入参解析）、`HttpDataCollector`（采集编排）、`HttpDataTransfer`（JDK HttpClient 纯传输）、`HttpDataParser`（信封解析）、`HttpDataConverter`（参数编码与实体映射）、`HttpDriver`/`HttpDataSource`/`HttpConnection`（java.sql 适配）；测试网关 `HttpTestGateway`（H2 后端，仅测试）。
- 当前有效口径：①执行链固定为 ParamterParser → Collector → Transfer → Parser → Converter，`HttpEngine` 只编排与拼 SQL 形状，不直发 HTTP、不解析信封；②地址四形态 `http(s)://` 与 `jdbc:http(s)://` 都认，库名取路径第一段、超时取 `timeoutMs/timeout/connectTimeout/socketTimeout`，缺省 30s；③完整 SELECT/UPDATE/DELETE/COUNT 全部下推网关（仿 `JdbcEngine.buildSelectSql`，无 keyset 分支），插入走基类 `executeInsertToTable` → `executeSql`；④错误不静默：非 2xx 或信封 `error` 必抛 `HttpDataException`（带状态码），查询至多重试 1 次、写不盲重试；⑤事务仅客户端累积（关自动提交先入队、`commit` 刷网关），无服务端单连接事务；Callable/生成键/Savepoint/大对象明确抛 `SQLFeatureNotSupportedException`。
- 易踩坑：①实体类名落到保留字（如 `User`）必须加 `@TableName`，否则 H2 报语法错误（测试实体已如此处理）；②JDBC/H2 路径列标签默认大写（`ID/UID`），File 路径小写，电池取数必须大小写不敏感，第一处假红就是别名键；③LIKE 大小写三引擎口径不同（H2 敏感、File 不敏感、Http 跟随服务端），同电池只断言大小写不依赖的谓词，敏感性单独用例分别断言；④`JdbcEngine` 为抽象类且本模块 `provided` 依赖 datasource-starter，测试须配极简 DataSource 直连或匿名子类，多数据源 `getExecutor(name)` 必须绑定命名数据源（与 `JdbcEngine` 同纪律）；⑤`META-INF/extensions` 索引名必须用接口 FQN，SPI 别名规范化为大写（`HTTP`）；⑥本仓 `Json` 门面序列化是 `Json.toJson` 不是 `stringify`，`JsonNode` 取值是 `getValue/toStringValue/toLongValue/toJsonObject/toJsonArray`，会话早段代码按 Jackson 风格写的 `asString/fields()/has()` 全部编译不过，已按真实 API 重写。
- 最近一次大任务结论：HTTP driver 全功能落地并通过三引擎同电池（11/11）：同一套断言在 `JdbcEngine`（H2 直连）、`HttpEngine`（真实 HTTP 网关 + H2 后端）、`FileEngine`（CSV）三组全绿；`java.sql.Driver` 双形态、`DriverManager`、Lambda 查询/计数/分页、insert/batch、错误透传、关闭幂等均有真实链路断言。网关端服务端参考实现未随制品发布（仅测试类），生产对端需按本模块信封自建。
- 2026-12-16 逐层 JUnit 收口：五层各写测试并全部真实链路断言（**52 run / 0 fail / 0 error / 0 skipped，`mvn -o clean test` MVN_EXIT=0**）——
  `HttpDataParamterParserTest`（10：四种地址形态、库名取第一段、显式凭据优先、超时键优先级与回落、SQL 分类含前导括号、参数顺序与 null 保留、结果只读）；
  `HttpDataTransferCollectorTest`（7：网关真实 query/update/batch 往返、认证头 `x-oauth-token` + `Bearer`、`/query` 端点与 JSON Content-Type、查询重试 1 次而写不重试、关闭后拒发、`/meta` 同样走解析层）；
  `HttpDataParserTest`（13：对象行/数组行/列缺失补齐/ReturnResult 双层信封/error 信封带 code/`code+success` 拒绝/非 2xx 带状态/非法 JSON/空响应/受影响行数/批量结果/结果只读）；
  `HttpDataConverterTest`（11：线缆值原样与递归、`$bytes` 标记、枚举/UUID/`java.sql` 时间、参数列表逐值转换、字符串与数字到目标类型、`$bytes` 还原、不可转换原样返回、蛇形列→驼峰字段、null 列跳过）。
- **逐层测试现已并入门户（2026-12-24，覆盖 2026-12-16 的保留口径）**：按全局 JUnit 红线不再为内部实现保留测试类，`HttpDataParamterParserTest` 10、`HttpDataParserTest` 13、`HttpDataConverterTest` 11 已删除，独立业务结论并入 `HttpEnginePortalTest` 经 `Engine`/`HttpDriver` 门户与可控 HTTP 桩、真实 H2 网关断言；`HttpDataTransferCollectorTest`（7）作为传输采集层测试暂留，后续可再评估并入门户。当前模块合计 30（portal 14、传输采集 7、天气示例 4、实体映射 5），与 clean 跑 surefire 30 一致。
- 新踩坑（本轮修掉的两个真缺陷 + 两个测试口径）：① **本仓 `Json.parse` 是宽松解析**，`"<html>not json</html>"` 不抛异常而是返回文本节点 → 旧 `parseQuery` 静默给出 0 行；`HttpDataParser` 现已加「信封首字符必须是 `{`」与「解析结果必须是对象」两道闸，分别抛 `INVALID_JSON` / `INVALID_ENVELOPE`（网关地址配错必须报错，不能变成空结果）。② **字段索引键是「字段名小写」**，`toCamel("user_id")` 得 `userId`，直接 `fields.get(camel)` 恒 null → `user_id/USER_ID` 静默映射失败；`findField` 必须再 `toLowerCase` 后命中。③ 造「传输失败」要用**裸 socket 接受即关**，服务端回 500 不算异常（`send()` 对任何状态码都返回 `RawResponse`，重试只发生在传输异常），拿 500 断言重试会得到相反结论。④ 会话早段按 Jackson 风格写的 `asString/fields()/has()` 在本仓 `JsonNode` 上编译不过；取值只能用 `getValue/toStringValue/toLongValue/toJsonObject/toJsonArray`。
- 单模块跑测试必须同时关两个开关：`mvn -o test -pl utils-support-datasource-parent/utils-support-http-starter "-Dmaven.test.skip=false" "-DskipTests=false"`（根 POM 与 `dev` profile 默认 `maven.test.skip=true`/`skipTests=true`，PowerShell 下 `-D` 参数必须带引号，否则被拆成 lifecycle phase）。
- 2026-12-16 传输层改门面后的口径与坑：① `HttpDataTransfer` 只依赖 common-starter 的 `HttpClient`（`HttpClientFactory.getClient()` 返回**全局单例**，内部按 `HttpClientExecutor` SPI 选 jdk/okhttp/httpclient5），**本层 close 只置标志、不关客户端**，否则会波及同进程其它调用方；② 门面自带按状态码的重试（`HttpRetrySupport`），必须 `request.setMaxRetries(0)` 关掉，否则「查询 2 次 / 写 1 次」会变成门面重试叠加本层重试；③ `ClientResponse` 对 4xx/5xx **不抛异常**（抛的是连接失败/超时），所以状态码仍能原样带回交给 `HttpDataParser` 带码报错——那条「裸 socket 接受即关才触发重试」的断言继续成立；④ `ClientResponse.getBodyString()` 可能为 null，收敛成 `RawResponse` 时必须回落空串。
- **天气预报示例的两个口径（都属测试夹具，与 HttpEngine 协议无关）**：① `forecast` 表用 `forecast_day` 而不是 `day`——`DAY` 是**网关后端 H2** 的保留字（日期时间单位），建表直接 `Syntax error ... expected "identifier"`；换 MySQL/其它后端通常可用，所以这是「每个后端方言各自决定」的事，HttpEngine 只把 SQL 原样下发、不解析标识符，也就没有方言约束；② 示例走真实 HTTP 网关 + 真实 SQL（H2 执行 DDL/INSERT/查询），**不访问外网**，避免用例依赖第三方天气服务的可用性与配额。
- **实体映射与 JDBC 同源（2026-12-16）**：`HttpDataConverter.toEntity` 只保留「值转换」（含 `$bytes`），**字段解析改由 `EntityFieldMapper.fieldFor` 统一**（注解列名优先，其次原样/小写/驼峰/宽松匹配）。所以 `@TableField("city_label")` 这类「字段名与列名不同」的实体在 HTTP 路径上同样能映射；`@TableField(exist=false)` / `@ColumnIgnore` 的字段既不读也不写（`HttpEntityMappingTest.ignoredFieldsAreNeverBound` 用两个同名列故意探它）。**不要再给 Http 单独写一套 setFieldValue/字段索引**——那是两条链路各修各的历史缺陷来源。
- **表名与 INSERT 列名也走注解**：`AbstractEngine.resolveTableName` 先看 `@TableName`（MyBatis-Plus 优先，其次 utils），`entityRow` 用 `EntityFieldMapper.persistentFields/columnOf` 生成列名；`HttpEntityMappingTest.insertUsesAnnotatedTableAndColumns` 用「类名 `Station` 但表是 `weather_station`」证明注解生效（不复用注解会插到不存在的 `station` 表）。
- **MyBatis-Plus 注解是可选依赖，且必须容忍其成员类型缺失**：主代码按 FQN 反射，classpath 无 MP 时整条注解规则跳过；测试要真正读到注解值，除 `mybatis-plus-annotation` 还要 `org.mybatis:mybatis`——`@TableField.jdbcType()` 的返回类型是 `org.apache.ibatis.type.JdbcType`，缺它会在反射取注解时抛 `NoClassDefFoundError`（产品代码已按「无注解」吞掉，探针里踩过）。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
