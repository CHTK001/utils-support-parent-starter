模块：utils-support-sonnetdb-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datasource-parent/utils-support-sonnetdb-starter｜构建：pom.xml｜最后更新：2026-12-17

## 1. 模块说明

- 一句话定位：SonnetDB（单节点多模型数据库）的 Java 接入：SQL 经 HTTP 数据面 `POST /v1/db/{db}/sql` 的 NDJSON 流执行、时序写入经 InfluxDB 兼容的 `POST /write` 行协议、写/DDL 可走二进制帧 `POST /v1/frame`，并封装远程轻事务；提供 SPI 别名 `sonnetdb` 的 `Engine`（通用读写）与 `SeriesEngine`（时序点/曲线/保留期）实现及独立客户端 `SonnetdbClient`。
- 依赖方向：上游 `utils-support-common-starter`（compile，Engine/SeriesEngine/Json/Wraps/SqlName 契约）、`utils-support-datasource-starter`（provided，AbstractEngine/EntityFieldMapper）；下游 = 任何需要 SonnetDB 作为 `Engine` 或时序后端的宿主（当前无本仓消费者，按需引入）。
- 边界：本模块只做「协议客户端 + 引擎适配」；不实现 SonnetDB 服务端、不做 KV/文档/向量/对象存储/MQ/Graph 专用客户端、不实现 h2c 先验知识传输与连接会话（见规则.md R1/R3：搬协议不等于搬服务端能力）。
- 装配入口：`META-INF/extensions/...engine.Engine`（`sonnetdb=...SonnetdbEngine`）与 `META-INF/extensions/...series.SeriesEngine`（`sonnetdb=...SonnetdbSeriesEngine`）。
- 协作契约：提供 `Engine`（`Engine.create("sonnetdb")`）与 `SeriesEngine`（`getNewExtension("sonnetdb", props)`）；消费 `JsonProvider`（经 `com.chua.common.support.lang.json.Json` 门面解析 NDJSON，不直接依赖 Jackson）。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| HTTP SQL 执行（`POST /v1/db/{db}/sql`，NDJSON 解析） | 支持 | `SonnetdbClient#sql`；协议核对 SonnetDB `docs/getting-started.md` 与 `src/SonnetDB/Endpoints/Handlers/SqlEndpointHandler.cs`；`SonnetdbClientTest` 17/17 |
| 非 2xx 与流内错误行统一映射 `SonnetdbException`（statusCode/errorCode） | 支持 | `SonnetdbClient#error` / `parseNdjson`；`SonnetdbClientTest#httpErrorMapsToStatusAndCode`、`#streamErrorLineFailsEvenOn200` |
| 缺失 `end` / `rowCount` 不一致判失败（不把截断当成功） | 支持 | `SonnetdbClient#parseNdjson`；`SonnetdbClientTest#missingEndIsIncompleteResult` |
| 行协议写入（`POST /write?db=&precision=`，204） | 支持 | `SonnetdbClient#lineProtocolWrite`；`SonnetdbClientTest#lineProtocolWriteCarriesDatabaseAndPrecision` |
| 建库（`POST /v1/db`，201 新建 / 200 已存在） | 支持 | `SonnetdbClient#createDatabase`；`SonnetdbClientTest#createDatabaseDistinguishesCreatedAndExisting` |
| 存活检查（`GET /healthz/live`） | 支持 | `SonnetdbClient#ping`、`SonnetdbEngine#ping`；`SonnetdbClientTest#pingReflectsHealthEndpoint` |
| `Engine` SPI（别名 `sonnetdb`）注册与取用 | 支持 | SPI 索引 + `@Spi("sonnetdb")`；`SonnetdbEngineTest#spiIndexResolvesEngine`（`Engine.create("sonnetdb")`） |
| Lambda 查询下推（投影 / WHERE / GROUP BY / HAVING / ORDER BY / 分页） | 支持 | `SonnetdbEngine#executeQueryFull`；`SonnetdbEngineTest#queryMapsRowsToEntity`、`#wherePlaceholderIsInlinedAsLiteral` |
| 物理分页（`SELECT COUNT(*)` + `LIMIT/OFFSET`，不全表加载） | 支持 | `SonnetdbEngine#executeCount`、`#appendPagination`；`SonnetdbEngineTest#pageUsesCountAndLimitOffset`、`#countPushesSelectCount` |
| 实体写入 insert / insertBatch / store（多行 VALUES） | 支持 | `SonnetdbEngine#store`、`#entityRow`；`SonnetdbEngineTest#storeWritesRealInsert` |
| 实体 UPDATE / DELETE（真实 DML，返回受影响行数） | 支持 | `SonnetdbEngine#executeUpdate`、`#executeDelete`；`SonnetdbEngineTest#updateWritesSetAndWhere`、`#deleteWritesWhereClause` |
| 原生 SQL 执行器（query / query(Class) / queryPage / execute / batch） | 支持 | `SonnetdbEngine#getExecutor` 内部类；`SonnetdbEngineTest#sqlExecutorUsesSameWire` |
| 数据源地址携带库名与 token（`EngineDataSource` 路径） | 支持 | `SonnetdbEngine#toSettings`；`SonnetdbEngineTest#dataSourceUrlCarriesDatabaseAndToken` |
| 时序点写入（`SeriesEngine#writePoint`，行协议 measurement/tag/field） | 支持 | `SonnetdbSeriesEngine#writePoint`；`SonnetdbSeriesEngineTest#writePointUsesLineProtocol` |
| 指标发现（`SeriesEngine#metrics`，按样本行数值列） | 支持 | `SonnetdbSeriesEngine#metrics`；`SonnetdbSeriesEngineTest#metricsReturnsNumericFieldsSorted`、`#metricsReturnsEmptyWhenMeasurementMissing` |
| 均值曲线（`SeriesEngine#series`，统一窗口降采样 + 指标唯一性约束） | 支持 | `SonnetdbSeriesEngine#series`、`#resolveSingleMetric`；`SonnetdbSeriesEngineTest#seriesDownsamplesIntoWindowBuckets`、`#seriesWithAmbiguousMetricThrows` |
| 保留期清理（`SeriesEngine#purge`，按时间点整行删除） | 支持 | `SonnetdbSeriesEngine#purge`；`SonnetdbSeriesEngineTest#purgeDeletesRowsBeforeTimestamp` |
| 二进制帧写入（`POST /v1/frame`，SQL Execute v1；信封 / varuint / 参数 kind / 错误帧） | 支持 | `SonnetdbFrame` 编解码 + `SonnetdbClient#executeFrame`；`SonnetdbFrameTest` 6/6；**真实 5.2.0 服务端 5081 h2c 回放 3/3**（DDL、参数化 INSERT→recordsAffected=1 且行可见、读语句回 `unsupported_capability`） |
| 远程轻事务（创建 / 事务内语句 / commit / rollback / 状态） | 支持 | `SonnetdbClient#beginTransaction`、`SonnetdbTransaction`；`SonnetdbClientTest#transactionCommitsStatements`、`#transactionCloseRollsBack`、`#transactionRejectsStatementsAfterCommit`、`#transactionRefreshesServerState` |
| 服务端参数绑定 | 不支持 | SonnetDB 线协议只接受 SQL 字符串；`?` 占位由 `SonnetdbEngine#bindLiterals` 在客户端转字面量（与官方 ADO 远程模式一致） |
| 多语句脚本 / `RETURNING` / 存储过程 / 多结果集 / 连接会话 / 事务 DML 批次 | 不支持 | 未封装 `/sql/batch`、`/sql/sessions`、`/sql/procedure`、`/transactions/{id}/sql/batch`；一条调用只发一条语句 |
| HTTP/2 h2c 先验知识（5081 专用口） | 降级 | 编解码与 h2c 服务端链路已用 Node h2 客户端在真实 5.2.0 上验证；但 Java 侧 JDK `HttpClient` 明文不支持 h2c，模块对 `http://` 端点调用 `executeFrame` 会如实收到服务端 `unsupported_transport`，需改连 TLS/ALPN 的 HTTPS 端点 |
| 其它模型客户端（KV / JSON 文档 / 全文 / 向量 / 对象存储 / SonnetMQ / Graph） | 不支持 | 本模块只覆盖 SQL、行协议与 SQL 帧三个入口 |
| 连接池与业务重试 | 降级 | 使用 JDK `HttpClient` 的共享连接池；不做业务重试（写操作重试可能重复提交），失败直接抛出 |
| 真实 SonnetDB 服务端运行行为（权限模型、截断策略、超时默认值） | 支持 | 2026-12-17 用 SonnetDB 5.2.0 Windows bundle 在 `127.0.0.1:5080` 实跑：REST/Engine/Series/事务 16/16、Frame（5081 h2c）3/3、Studio 浏览器逐控件 31/31；证据见 `D:\ch\验收报告\07-平台能力\SonnetDB 数据接入\` |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.lang.datasource.engine.Engine | sonnetdb | com.chua.sonnetdb.support.engine.SonnetdbEngine | utils-support-sonnetdb-starter | 支持 | `META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine` 索引 + `@Spi("sonnetdb")`；`SonnetdbEngineTest#spiIndexResolvesEngine` |
| com.chua.common.support.lang.datasource.series.SeriesEngine | sonnetdb | com.chua.sonnetdb.support.engine.SonnetdbSeriesEngine | utils-support-sonnetdb-starter | 支持 | `META-INF/extensions/com.chua.common.support.lang.datasource.series.SeriesEngine` 索引 + `@Spi("sonnetdb")`；`SonnetdbSeriesEngineTest#spiResolvesSeriesEngine`（`getNewExtension(name, props)`） |
| com.chua.common.support.lang.json.JsonProvider | - | -（消费） | utils-support-sonnetdb-starter | 支持 | `com.chua.common.support.lang.json.Json.parse` 经 SPI 取默认实现解析 NDJSON；本模块不直接依赖 Jackson，见 `SonnetdbClient#parseNdjson` |

## 4. 任务：已完成

- ~~新增 SonnetDB 模块（Engine + Client）~~（2026-12-16，证据：`mvn -o -f utils-support-datasource-parent/utils-support-sonnetdb-starter/pom.xml clean compile` BUILD SUCCESS；`mvn -o ... test -Dmaven.test.skip=false -DskipTests=false` Tests run: 24, Failures: 0, Errors: 0, Skipped: 0，与源码 `@Test` 24 个一致）
- ~~模块登记与索引同步~~（2026-12-16，证据：`utils-support-datasource-parent/pom.xml` `<modules>` 增行；父 README 模块表与根 README 模块计数同步）
- ~~补 `SeriesEngine`（时序点/指标发现/均值曲线/保留期）~~（2026-12-17，证据：`clean test` Tests run: 36, Failures: 0, Errors: 0, Skipped: 0（Client 11 + Engine 13 + Series 12，与源码 `@Test` 36 个一致）；`SonnetdbSeriesEngineTest#spiResolvesSeriesEngine` 证明 `SeriesEngine` 索引可发现）
- ~~补二进制帧（Frame v1 SQL Execute）与远程轻事务封装~~（2026-12-17，证据：`clean test` Tests run: 48, Failures: 0, Errors: 0, Skipped: 0（Client 17 + Frame 6 + Engine 13 + Series 12，与源码 `@Test` 48 个一致）；`SonnetdbFrameTest` 覆盖信封/参数 kind/错误帧/上限，`SonnetdbClientTest` 覆盖真实 `/v1/frame` 与 `/sql/transactions` 链路）
- ~~真实服务端生产级验收（SonnetDB 5.2.0 Windows bundle）~~（2026-12-17，证据：后端探针 16/16、Frame h2c 回放 3/3、Studio 浏览器逐控件 31/31；报告 `D:\ch\验收报告\07-平台能力\SonnetDB 数据接入\SonnetDB 数据接入.md`，截图与 `results*.json` 同目录）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 连接会话（`/sql/sessions`）未封装：轻事务不依赖它（服务端缺头时按无会话处理）；需要 pin 库/锁语义时再补。
- Frame 的 Java 传输：服务端 SQL Execute 要求真实 HTTP/2；JDK `HttpClient` 明文不支持 h2c，只能连 TLS/ALPN 的 HTTPS 端点。若部署只有明文 5080/5081，Java 侧须由 h2 客户端（Node 已实测）或反代终止 TLS 承载。

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`SonnetdbSettings`（record 配置，地址归一化 + 路径即库名）、`SonnetdbClient`（REST/NDJSON/错误映射/行协议/建库/存活/帧/事务）、`SonnetdbSqlResult`（列+行+影响行数）、`SonnetdbException`（statusCode/errorCode）、`SonnetdbFrame`（Frame v1 编解码，含 `encodeResponse/encodeError`）、`SonnetdbTransaction` + `SonnetdbIsolation`（轻事务句柄与隔离级别）、`SonnetdbEngine`（`executeNewQuery` / `executeQueryFull` / `executeUpdate` / `executeDelete` / `store` / `getExecutor`）、`SonnetdbSeriesEngine`（`writePoint` / `metrics` / `series` / `purge`）。
- 当前有效口径：线协议只收 SQL 字符串 → 参数在客户端内联字面量；`page()` 走 `COUNT(*)` + `LIMIT/OFFSET` 下推（覆盖了默认的「全量加载再内存截取」）；实体列名 = 注解列名或字段驼峰转下划线，标识符经 `SqlName` 白名单；结果行映射复用 `EntityFieldMapper`，不另写映射。时序侧：写入走行协议（measurement=`target`、tag=`monitor_id`、field=指标名），读取走 SQL（时间列固定 `time`，只读本引擎写入的形状）；指标发现按「样本行里是 JSON number 的列」判定；`purge` 按时间点整行删除（`metricName` 仅校验，同口径 QuestDB）。帧侧：service=3/op=2 只做写与 DDL（读会回 `unsupported_capability`），**要求真实 HTTP/2**（h2c 5081 或 TLS/ALPN；JDK 明文不支持 h2c，HTTP/1.1 会被回 `unsupported_transport`），错误帧 HTTP 仍是 200（Flags=3）；事务侧：创建事务走 `/sql/transactions`，语句走 `.../{id}/sql`（NDJSON），终态 204，`serializable` 是乐观提交校验。
- 易踩坑：① `SonnetdbSettings` 的紧凑构造器会把 URL 路径首段当库名并剥离路径，所以 `http://host:5080/metrics` 与 `database=metrics` 等价，不要再手工拼 `/v1/db` 路径；② NDJSON 必须校验 `end` 行，缺它说明响应被截断（服务端流式输出）；③ 行协议 `precision` 缺省是纳秒（InfluxDB 行为），写毫秒时间戳要显式 `ms`；④ 本模块 `depends` 的 `utils-support-datasource-starter` 是 provided，宿主必须自己带（否则 `AbstractEngine` 缺类）；⑤ 点写入的值一律带小数点（`BigDecimal.valueOf(v).toPlainString()`），避免同一 field 先写整型再写浮点造成 schema 冲突，也不用科学计数法；⑥ `SeriesEngine` 有构造参数，门户是 `getNewExtension(name, props)`，`getExtension(name)` 对带参实现恒 null 属框架设计；⑦ 指标发现对「measurement 不存在」（服务端 `sql_error`）按无数据处理返回空，曲线查询失败仍照契约抛出；⑧ 帧参数只支持 `Long/Double/Boolean/String/byte[]/null`（类型按 Java 类型推断），时间/Decimal/向量需精确类型时走 REST；`streamId` 必须落在 unsigned 32 位；⑨ 事务句柄非线程安全，`close()` 在 active 时会尽力 rollback，已终态时 commit/rollback 本地幂等；⑩ 构建若出现 `The POM for com.chua:utils-support-datasource-starter ... is invalid`，是本地仓里它引用的父 POM 过旧（缺 `mybatis-plus-annotation`/`org.mybatis` 的 dependencyManagement），已在本轮用 `mvn -o -N install -f pom.xml` 重装根 POM 修复，不要再改本模块 POM；⑪ 服务端 `DELETE` 必须带 `WHERE`（`DELETE FROM t` 直接 `sql_parse_error: 期望 token KeywordWhere`），清表用 `DELETE ... WHERE id >= 0`；⑫ 主键重复时报 `table_unique_violation`，但文案是「table 'x' 已经存在」，不要误判成建表冲突；⑬ 发行包 `sonnetdb-data/.system/users.json` 预置了 `admin`，直接走向导会报「用户 'admin' 已存在」，验收/新装前先清空数据目录；⑭ 发行包 `appsettings.json` 预置静态 token `SonnetDBServer:Tokens.sonnetdb-admin-token=admin`，可先用它做 API 探测，但向导仍会生成一枚 `tsl_...` 初始 token（明文只在提交时可见）。
- 最近一次大任务结论：2026-12-16 新增模块（Client 11 + Engine 13 = 24/24）；2026-12-17 依次补 `SeriesEngine`（+12=36）、Frame/事务（+12=48），并完成真实 SonnetDB 5.2.0 生产级验收：后端 16/16、Frame h2c 3/3、Studio 逐控件 31/31（报告 `D:\ch\验收报告\07-平台能力\SonnetDB 数据接入\`）。协议依据官方文档 + Server 源码 + 真机行为校正，Frame 的 Java 传输限制已在 README/MODULE 标明。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
