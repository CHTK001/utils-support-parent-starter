模块：utils-support-sonnetdb-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datasource-parent/utils-support-sonnetdb-starter｜构建：pom.xml｜最后更新：2026-12-16

## 1. 模块说明

- 一句话定位：SonnetDB（单节点多模型数据库）的 Java 接入：SQL 经 HTTP 数据面 `POST /v1/db/{db}/sql` 的 NDJSON 流执行、时序写入经 InfluxDB 兼容的 `POST /write` 行协议，提供 SPI 别名 `sonnetdb` 的 `Engine` 实现与独立客户端 `SonnetdbClient`。
- 依赖方向：上游 `utils-support-common-starter`（compile，Engine/Json/Wraps/SqlName 契约）、`utils-support-datasource-starter`（provided，AbstractEngine/EntityFieldMapper）；下游 = 任何需要 SonnetDB 作为 `Engine` 后端的宿主（当前无本仓消费者，按需引入）。
- 边界：本模块只做「协议客户端 + Engine 适配」；不实现 SonnetDB 服务端、不做 KV/文档/向量/对象存储/MQ/Graph 专用客户端、不实现 HTTP/2 Frame 协议、不封装事务会话与多语句脚本（见规则.md R1/R3：搬协议不等于搬服务端能力）。
- 装配入口：`META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine` 索引一行 `sonnetdb=com.chua.sonnetdb.support.engine.SonnetdbEngine`。
- 协作契约：提供 `Engine`（`Engine.create("sonnetdb")`）；消费 `JsonProvider`（经 `com.chua.common.support.lang.json.Json` 门面解析 NDJSON，不直接依赖 Jackson）。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| HTTP SQL 执行（`POST /v1/db/{db}/sql`，NDJSON 解析） | 支持 | `SonnetdbClient#sql`；协议核对 SonnetDB `docs/getting-started.md` 与 `src/SonnetDB/Endpoints/Handlers/SqlEndpointHandler.cs`；`SonnetdbClientTest` 11/11 |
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
| 服务端参数绑定 | 不支持 | SonnetDB 线协议只接受 SQL 字符串；`?` 占位由 `SonnetdbEngine#bindLiterals` 在客户端转字面量（与官方 ADO 远程模式一致） |
| 多语句脚本 / 事务会话 / `RETURNING` / 存储过程 / 多结果集 | 不支持 | 未封装 `/sql/batch`、`/sql/sessions`、`/sql/procedure` 端点；一条调用只发一条语句 |
| HTTP/2 Frame 协议（`POST /v1/frame`） | 不支持 | 未实现二进制信封编解码，仅用 REST NDJSON |
| 其它模型客户端（KV / JSON 文档 / 全文 / 向量 / 对象存储 / SonnetMQ / Graph） | 不支持 | 本模块只覆盖 SQL 与行协议两个入口 |
| 连接池与业务重试 | 降级 | 使用 JDK `HttpClient` 的共享连接池；不做业务重试（写操作重试可能重复提交），失败直接抛出 |
| 真实 SonnetDB 服务端运行行为（权限模型、截断策略、超时默认值） | 未实测 | 本仓无 SonnetDB 服务端；验收为本地 `HttpServer` 桩走真实 HTTP 链路，协议依据官方文档与 Server 源码 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.lang.datasource.engine.Engine | sonnetdb | com.chua.sonnetdb.support.engine.SonnetdbEngine | utils-support-sonnetdb-starter | 支持 | `META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine` 索引 + `@Spi("sonnetdb")`；`SonnetdbEngineTest#spiIndexResolvesEngine` |
| com.chua.common.support.lang.json.JsonProvider | - | -（消费） | utils-support-sonnetdb-starter | 支持 | `com.chua.common.support.lang.json.Json.parse` 经 SPI 取默认实现解析 NDJSON；本模块不直接依赖 Jackson，见 `SonnetdbClient#parseNdjson` |

## 4. 任务：已完成

- ~~新增 SonnetDB 模块（Engine + Client）~~（2026-12-16，证据：`mvn -o -f utils-support-datasource-parent/utils-support-sonnetdb-starter/pom.xml clean compile` BUILD SUCCESS；`mvn -o ... test -Dmaven.test.skip=false -DskipTests=false` Tests run: 24, Failures: 0, Errors: 0, Skipped: 0，与源码 `@Test` 24 个一致）
- ~~模块登记与索引同步~~（2026-12-16，证据：`utils-support-datasource-parent/pom.xml` `<modules>` 增行；父 README 模块表与根 README 模块计数同步）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 真实 SonnetDB 服务端联调（TCP 5080）：本仓无服务端且未获授权启动外部容器，`ping`/建库/写入/权限拒绝等运行期行为待真实实例复验。
- HTTP/2 Frame 协议与事务会话：如后续需要高吞吐写入或显式事务，再按 `docs/sql-execute-frame.md` 与 `/sql/sessions` 契约补齐，不在本次范围。

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`SonnetdbSettings`（record 配置，地址归一化 + 路径即库名）、`SonnetdbClient`（REST/NDJSON/错误映射/行协议/建库/存活）、`SonnetdbSqlResult`（列+行+影响行数）、`SonnetdbException`（statusCode/errorCode）、`SonnetdbEngine`（`executeNewQuery` / `executeQueryFull` / `executeUpdate` / `executeDelete` / `store` / `getExecutor`）。
- 当前有效口径：线协议只收 SQL 字符串 → 参数在客户端内联字面量；`page()` 走 `COUNT(*)` + `LIMIT/OFFSET` 下推（覆盖了默认的「全量加载再内存截取」）；实体列名 = 注解列名或字段驼峰转下划线，标识符经 `SqlName` 白名单；结果行映射复用 `EntityFieldMapper`，不另写映射。
- 易踩坑：① `SonnetdbSettings` 的紧凑构造器会把 URL 路径首段当库名并剥离路径，所以 `http://host:5080/metrics` 与 `database=metrics` 等价，不要再手工拼 `/v1/db` 路径；② NDJSON 必须校验 `end` 行，缺它说明响应被截断（服务端流式输出）；③ 行协议 `precision` 缺省是纳秒（InfluxDB 行为），写毫秒时间戳要显式 `ms`；④ 本模块 `depends` 的 `utils-support-datasource-starter` 是 provided，宿主必须自己带（否则 `AbstractEngine` 缺类）。
- 最近一次大任务结论：2026-12-16 新增模块并完成门户测试（Client 11 + Engine 13 = 24/24），协议部分依据 SonnetDB 官方文档与 Server 源码核对，未接真实服务端。
