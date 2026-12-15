模块：utils-support-http-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datasource-parent/utils-support-http-starter｜构建：pom.xml｜最后更新：2026-12-15

## 1. 模块说明

- 一句话定位：HTTP 数据源适配模块：`HttpEngine` 门面 + `java.sql.Driver` 适配，内部用自研 SQL-over-HTTP 协议实现 ORM 语义。
- 依赖方向：上游（本模块依赖 `utils-support-common-starter` 契约、`utils-support-datasource-starter` 的 `AbstractEngine` 基类（provided））；下游（宿主装配后经 `Engine.create("http")` 或 `DriverManager` 使用）。
- 边界：归属本模块的是 HTTP 传输、采集、响应解析、参数解析与格式转换；不归属任何具体业务表规则、渠道规则或上层业务持久化（见规则.md R1/R2）。
- 装配入口：SPI 索引 `META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine` 登记 `http`；JDBC 入口 `META-INF/services/java.sql.Driver` 登记 `HttpDriver`。
- 协作契约（与相邻模块）：复用 `Engine`/`SqlExecutor`/`Dialect` 契约；对端 SQL-over-HTTP 网关由本模块定义信封，服务端参考实现在测试网关。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| `Engine.create("http")` 门面（Lambda 查询/计数/分页/插入/更新/删除/批量） | 支持 | `HttpEnginePortalTest`（Lambda 查询、分页、insert/batch、错误透传）；`mvn -o test -Dtest=HttpEnginePortalTest` 11/11 |
| 原生 SQL（查询/更新/分页/计数/存在性/批量）经 `SqlExecutor` | 支持 | `HttpEnginePortalTest.threeEnginesSameBattery` 与 `jdbcAndHttpWriteRoundTrip` |
| `java.sql.Driver` 双形态（`http://...` 与 `jdbc:http://...`） | 支持 | `HttpEnginePortalTest.driverBothUrlForms`、`driverManagerAndDataSource`；`META-INF/services/java.sql.Driver` |
| URL 参数解析（`user/password/timeoutMs`、库名） | 支持 | `HttpEnginePortalTest.urlParserForms` |
| 五层分工（`HttpDataParamterParser` 解析入参、`HttpDataCollector` 采集、`HttpDataTransfer` 传输、`HttpDataParser` 解析响应、`HttpDataConverter` 格式/实体转换） | 支持 | 五层类落盘于 `com.chua.http.support.engine`；电池全链路真实 HTTP 往返 |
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

- ~~README 建设：线缆协议/地址形态/五层分工/JDBC 事务口径/11 项门户测试逐项说明~~（2026-12-15，证据：README.md 与 `HttpEngine`/`HttpDataTransfer`/`HttpDataParser`/`HttpConnection`/`HttpEnginePortalTest` 源码逐项核对；编码 BOM=0/FFFD=0）

- ~~新增 HTTP driver 全功能实现（五层分工 + HttpEngine 门面 + java.sql.Driver 双形态）并完成三引擎同电池对照~~（2026-12-15，证据：`mvn -o clean compile` EXIT=0；门户测试 `HttpEnginePortalTest` 11 run / 0 fail / 0 error / 0 skipped，`@Test` 11 个三者相等；编码 FILES=21 BOM=0 NOT_UTF8=0 REPLACEMENT_CHAR=0；跨模块持久层引用 grep=0）
- ~~P3C 逐文件深度审查修复 http-starter 大括号与反射门户~~（2026-12-15，证据：HttpDataConverter 25 处、HttpDataParamterParser/HttpDataParser 各 1 处单语句补大括号，字段 `setAccessible(true)` 改 `ReflectUtils.setAccessibleAccessible`，编码 BOM=0/UTF8=OK/FFFD=0；三个文件 class 均已落盘（08:54:13–08:54:14）且新于源码，退出码以命令回传为准）
- ~~P3C 逐文件深度审查修复 HttpTestGateway 经典池工厂~~（2026-12-15，证据：`Executors.newFixedThreadPool(4, ...)` 改显式 `ThreadPoolExecutor(4, 4, 0L, LinkedBlockingQueue, 同一 http-test-gateway 工厂)`，编码 BOM=0/UTF8=OK/FFFD=0；`mvn -o -q test-compile -DskipTests` EXIT=0）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 文件管理页浏览器验收收尾（与本模块无关，归 `pages/filesystem`）：复制/粘贴写链路、成功删除/还原、深色主题、窄视口、下载/打包事件、属性面板、预览键隔离与末行几何（原因：共享 8848 多次失听/挂载失败，待稳定窗口复跑；前置：单实例冷启 vite 并等 deps 就绪）

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`HttpEngine`（`@Spi("http")`，继承 `AbstractEngine`）、`HttpDataParamterParser`（URL/SQL 入参解析）、`HttpDataCollector`（采集编排）、`HttpDataTransfer`（JDK HttpClient 纯传输）、`HttpDataParser`（信封解析）、`HttpDataConverter`（参数编码与实体映射）、`HttpDriver`/`HttpDataSource`/`HttpConnection`（java.sql 适配）；测试网关 `HttpTestGateway`（H2 后端，仅测试）。
- 当前有效口径：①执行链固定为 ParamterParser → Collector → Transfer → Parser → Converter，`HttpEngine` 只编排与拼 SQL 形状，不直发 HTTP、不解析信封；②地址四形态 `http(s)://` 与 `jdbc:http(s)://` 都认，库名取路径第一段、超时取 `timeoutMs/timeout/connectTimeout/socketTimeout`，缺省 30s；③完整 SELECT/UPDATE/DELETE/COUNT 全部下推网关（仿 `JdbcEngine.buildSelectSql`，无 keyset 分支），插入走基类 `executeInsertToTable` → `executeSql`；④错误不静默：非 2xx 或信封 `error` 必抛 `HttpDataException`（带状态码），查询至多重试 1 次、写不盲重试；⑤事务仅客户端累积（关自动提交先入队、`commit` 刷网关），无服务端单连接事务；Callable/生成键/Savepoint/大对象明确抛 `SQLFeatureNotSupportedException`。
- 易踩坑：①实体类名落到保留字（如 `User`）必须加 `@TableName`，否则 H2 报语法错误（测试实体已如此处理）；②JDBC/H2 路径列标签默认大写（`ID/UID`），File 路径小写，电池取数必须大小写不敏感，第一处假红就是别名键；③LIKE 大小写三引擎口径不同（H2 敏感、File 不敏感、Http 跟随服务端），同电池只断言大小写不依赖的谓词，敏感性单独用例分别断言；④`JdbcEngine` 为抽象类且本模块 `provided` 依赖 datasource-starter，测试须配极简 DataSource 直连或匿名子类，多数据源 `getExecutor(name)` 必须绑定命名数据源（与 `JdbcEngine` 同纪律）；⑤`META-INF/extensions` 索引名必须用接口 FQN，SPI 别名规范化为大写（`HTTP`）；⑥本仓 `Json` 门面序列化是 `Json.toJson` 不是 `stringify`，`JsonNode` 取值是 `getValue/toStringValue/toLongValue/toJsonObject/toJsonArray`，会话早段代码按 Jackson 风格写的 `asString/fields()/has()` 全部编译不过，已按真实 API 重写。
- 最近一次大任务结论：HTTP driver 全功能落地并通过三引擎同电池（11/11）：同一套断言在 `JdbcEngine`（H2 直连）、`HttpEngine`（真实 HTTP 网关 + H2 后端）、`FileEngine`（CSV）三组全绿；`java.sql.Driver` 双形态、`DriverManager`、Lambda 查询/计数/分页、insert/batch、错误透传、关闭幂等均有真实链路断言。网关端服务端参考实现未随制品发布（仅测试类），生产对端需按本模块信封自建。
