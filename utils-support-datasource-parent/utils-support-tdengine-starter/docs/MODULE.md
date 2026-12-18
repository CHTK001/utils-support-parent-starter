模块：utils-support-tdengine-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datasource-parent/utils-support-tdengine-starter｜构建：pom.xml｜最后更新：2026-12-17

## 1. 模块说明

- 一句话定位：TDengine 时序数据库适配：`Engine`（继承 `JdbcEngine`，REST/native JDBC 连接）+ 方言 + `SeriesEngine`（InfluxDB Schemaless 点写入、指标发现、窗口曲线、保留期）+ taosAdapter REST 客户端。
- 依赖方向：上游 `utils-support-datasource-starter`（provided，JdbcEngine/Dialect 契约）、`utils-support-common-starter`（compile，SeriesEngine/Json/Wraps/SqlName）；下游 = 需要 TDengine 作为 `Engine` 或时序后端的宿主（当前无本仓消费者）。
- 边界：本模块只做「JDBC 引擎 + REST 客户端 + 时序契约适配」；不实现 TDengine 服务端、不做 STABLE/子表建模、不做批量 ILP 打包、不携带 JDBC 驱动（驱动属部署决定，宿主 runtime 引入 `com.taosdata.jdbc:taos-jdbcdriver`）。
- 装配入口：`META-INF/extensions/...engine.Engine`（`tdengine`）、`...dialect.Dialect`（`tdengine`）、`...series.SeriesEngine`（`tdengine`）。
- 协作契约：提供 `Engine`（`Engine.create("tdengine")`）、`SeriesEngine`（`getNewExtension("tdengine", props)`，有构造参数）、`Dialect`；消费 `JsonProvider`（经 `Json` 门面解析 tcAdapter 响应）。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| `Engine`（JDBC，REST `jdbc:TAOS-RS` / native `jdbc:TAOS`） | 支持 | `TdengineEngine`（`@Spi("tdengine")`）+ SPI 索引；`TdengineEngineTest` 5/5 |
| 方言（反引号、`LIMIT n OFFSET m`、类型映射） | 支持 | `TdengineDialect` + `META-INF/dialect-env/tdengine.env`；`TdengineEngineTest` 方言断言 |
| REST 客户端（`POST /rest/sql[/{db}]`，3.x `code/column_meta/data` 与 2.x `status/head` 双形状） | 支持 | `TdengineClient`；`TdengineClientTest` 14/14（本地 HTTP 桩） |
| REST 错误映射（`code/desc` → `TdengineException(statusCode, code)`） | 支持 | `TdengineClient#error`；`TdengineClientTest#errorBodyMapsToCode` |
| Schemaless 行协议写入（`POST /influxdb/v1/write?db=&precision=`，成功 204） | 支持 | `TdengineClient#writeLineProtocol`；`TdengineClientTest#schemalessWriteCarriesDbAndPrecision` |
| `SeriesEngine` 点写入（measurement/tag/field，自动建表） | 支持 | `TdengineSeriesEngine#writePoint`；`TdengineSeriesEngineTest#writePointUsesSchemalessLineProtocol` |
| 指标发现（样本行数值列） | 支持 | `TdengineSeriesEngine#metrics`；`TdengineSeriesEngineTest#metricsReturnsNumericFieldsSorted`、`#metricsReturnsEmptyWhenTableMissing` |
| 均值曲线（窗口降采样 + 指标唯一性约束） | 支持 | `TdengineSeriesEngine#series`；`TdengineSeriesEngineTest#seriesDownsamplesIntoWindowBuckets`、`#seriesWithAmbiguousMetricThrows` |
| 保留期清理（`DELETE ... WHERE ts < before` 整行） | 支持 | `TdengineSeriesEngine#purge`；`TdengineSeriesEngineTest#purgeReturnsAffectedOrUnknown` |
| 批量 ILP 打包 / STABLE-DDL 建模 / 流计算 | 不支持 | 本模块未实现（README §5 边界） |
| JDBC 驱动内置 | 不支持 | 驱动属部署决定，宿主 runtime 引入；缺驱动时首次建连报 `No suitable driver`；TAOS-RS 驱动自身还需 `httpclient/httpcore/commons-logging/fastjson` |
| 真实 TDengine 实例链路 | 支持 | 2026-12-17 实测 TDengine 3.3.5.0（`192.168.200.200:6041`）：探针 10/10（REST、SeriesEngine、TAOS-RS JDBC `querySql`）、容器重启后数据仍在、错误口令 `code=855`；证据 `D:\ch\验收报告\07-平台能力\TDengine 数据接入\results-api.txt` |
| 浏览器（taosExplorer）验收 | 不支持 | 3.3 镜像自带 Explorer 首次使用强制邮箱+验证码注册（需 Explorer 配置 SMTP/联网），本机与 200.200 均不满足；已截图记录注册页作为阻塞证据 |
| 数据源中心（monitor 前端 `#/datasource`，JDBC 类型）接入 | 未实测 | 通道已具备：`JdbcDriverUtils` 已映射 `jdbc:taos-rs:` → `com.taosdata.jdbc.rs.RestfulDriver`，页面上传驱动 jar 后建连；单 jar 必须自包含（见 §7 ⑥）。2026-12-17 浏览器验收被 194 环境（monitor 2–10 分钟重启、8848 属主轮换）阻塞，探针与合并驱动 jar 已就绪 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.lang.datasource.engine.Engine | tdengine | com.chua.tdengine.support.engine.TdengineEngine | utils-support-tdengine-starter | 支持 | `META-INF/extensions/...engine.Engine` 索引 + `@Spi("tdengine")`；`TdengineEngineTest` |
| com.chua.common.support.lang.datasource.series.SeriesEngine | tdengine | com.chua.tdengine.support.engine.TdengineSeriesEngine | utils-support-tdengine-starter | 支持 | `META-INF/extensions/...series.SeriesEngine` 索引 + `@Spi("tdengine")`；`TdengineSeriesEngineTest#spiResolvesSeriesEngine`（`getNewExtension(name, props)`） |
| com.chua.common.support.lang.datasource.dialect.Dialect | tdengine | com.chua.tdengine.support.dialect.TdengineDialect | utils-support-tdengine-starter | 支持 | `META-INF/extensions/...dialect.Dialect` 索引；`TdengineEngineTest` 方言 env 属性 |
| com.chua.common.support.lang.json.JsonProvider | - | -（消费） | utils-support-tdengine-starter | 支持 | `TdengineClient` 经 `Json.parse` 解析 REST 响应，不直接依赖 Jackson |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖；gen-module-docs -Verify）
- ~~补 `SeriesEngine` 与 taosAdapter REST 客户端~~（2026-12-17，证据：`mvn -o ... clean test` Tests run: 34, Failures: 0, Errors: 0, Skipped: 0（Engine 5 + Client 14 + Series 15，与源码 `@Test` 34 个一致）；SPI 索引新增 `series.SeriesEngine`）
- ~~真实 TDengine 实例联调与生产级验收~~（2026-12-17，证据：TDengine 3.3.5.0 容器 @`192.168.200.200:6041`（named volume `tdengine-accept-data`）；模块探针 10/10、重启持久化、鉴权负路径；报告 `D:\ch\验收报告\07-平台能力\TDengine 数据接入\TDengine 数据接入.md`）
- ~~最新构建复核（单测 + 真机）~~（2026-12-18，证据：`mvn -o clean test` → `Tests run: 34, Failures: 0, Errors: 0, Skipped: 0`；用该次 `target/classes` + `taos-jdbcdriver-3.3.0-all.jar`（自包含）重跑真机探针 → `RESULT PASS`，10/10）

## 5. 任务：进行中

- 数据源中心浏览器验收（2026-12-17 起）：monitor 前端 `#/datasource` 新建 JDBC 数据源 → 上传 TDengine REST 合并驱动 jar → 保存 → 测试连接 → 删除还原。**登录闸门已于 2026-12-18 08:07 解除**（部署最新 `spring-support-common-starter` + 重启，`POST /v2/user/login` 恢复 `00000`），登录与页面挂载均已实测通过；**当前仅剩 monitor 稳定性**（194 启动需 ~1.6GB，free 不足时反复重启，登录随后 502）。探针 `temp/tdengine-accept/probe/ui-datasource-accept.cjs` 与合并 jar `temp/tdengine-accept/taos-jdbcdriver-3.3.0-all.jar` 就绪，窗口内即可跑完。

## 6. 任务：未完成

- 数据源中心逐控件验收：等 194 解除「人机验证」闸门（或让登录页重新渲染验证控件）后执行；在此之前派浏览器验收必然空转。
- 浏览器（taosExplorer）逐控件验收：3.3 镜像 Explorer 首次使用强制邮箱+验证码注册且要求 Explorer 配 SMTP 与联网，本机与 200.200 均不满足；不作为本模块验收载体。
- 批量 ILP 打包与 STABLE/子表显式建模：当前仅单点 Schemaless 写入与 JDBC 原生 SQL。
- JDBC 驱动依赖收敛：TAOS-RS 除驱动 jar 外还需 `httpclient/httpcore/commons-logging/fastjson`，当前由部署侧提供，未写进任何 POM（驱动属部署决定）。

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`TdengineEngine`（JDBC 引擎，URL 拼接/连接池）、`TdengineDialect`、`TdengineClient`（REST SQL + Schemaless + 错误映射 + URL 归一化补 6041）、`TdengineResult`、`TdengineException`、`TdengineSeriesEngine`（writePoint/metrics/series/purge）。
- 当前有效口径：REST SQL 走 `/rest/sql/{db}`（3.x；未配库走 `/rest/sql`）；响应同时兼容 3.x `code/column_meta/data` 与 2.x `status/head`，`code!=0` 或 `status=error` 即失败；Schemaless 写入 `POST /influxdb/v1/write?db=&precision=ms`，measurement=`target`、tag=`monitor_id`、field=指标名；**时间列是 `_ts`**（3.x Schemaless 默认），tag 落 `NCHAR`，查询按 `'7'` 字符串比较；REST 的 `_ts` 返回 ISO-8601 字符串，模块转毫秒后降采样；`metrics` 按样本行 JSON number 判定；`purge` 整行删除（`metricName` 仅校验）。
- 易踩坑：① `Engine` 是 JDBC 通道，需要宿主提供 `taos-jdbcdriver`，且 TAOS-RS 驱动自身还依赖 `httpclient/httpcore/commons-logging/fastjson`（验收时未带齐会报 `NoClassDefFoundError: org/apache/http/conn/HttpClientConnectionManager` 或 `fastjson.JSONException`）；REST 客户端与 `SeriesEngine` 不需要驱动。② `TdengineClient` 的 `db` 为空时只走 `/rest/sql`，Schemaless 写入必须有库名否则直接拒绝。③ **时间列不是 `ts` 而是 `_ts`**（3.x Schemaless），按 `ts` 查询会回 `code=9730 Invalid column name: ts`；`ts` 只作为兼容列在指标发现时跳过。④ Schemaless 的 tag 值落 `NCHAR`（`monitor_id` 长度为 2/字符串），查询用 `monitor_id = '7'`，别用未加引号的数字。⑤ `TdengineResult.rowsAffected` 取自 `affected_rows` 列（写入）或 `rows` 字段（无列响应），DDL 为 0。⑥ **数据源中心上传的驱动 jar 必须自包含**：`JdbcDriverSupport` 用「平台类加载器为父」的 `URLClassLoader`（隔离应用 classpath，避免驱动同名类冲突），因此 TAOS-RS 单 jar 里必须同时打包 slf4j-api / httpclient / httpcore / commons-logging / commons-codec / fastjson；只上传 `taos-jdbcdriver` 本体时类加载阶段能过、建连即 `ClassNotFoundException: org.apache.http.conn.HttpClientConnectionManager`。合并脚本 `temp/tdengine-accept/build-fat-driver.ps1`，产物 2.5 MB，只在合并 jar 一个 classpath 下实测 `SELECT COUNT(*) FROM probe_device` = 1（`RestDriverOnlyProbe`）。⑦ 浏览器验收阻塞：3.3 镜像自带 taosExplorer 首次必须邮箱+验证码注册且要求 SMTP/联网，不要把它当成模块缺陷；载体改用 monitor 数据源中心。⑧ 验收容器：`tdengine/tdengine:3.3.5.0`（经 `docker.m.daocloud.io` 镜像），端口 6041/6030/6060，卷 `tdengine-accept-data`；重启持久化已实测。
- 最近一次大任务结论：2026-12-17 补 `SeriesEngine` + REST 客户端（34/34 单测：Engine 5 + Client 14 + Series 15），并在真实 TDengine 3.3.5.0 上完成 API 级生产验收（10/10 + 重启持久化）；真机暴露并修正两处口径——时间列 `_ts`、`_ts` 为 ISO 字符串，tag 为 NCHAR。数据源中心浏览器验收通道已打通到「驱动上传 + 建连」所需条件（单 jar 自包含 + URL 前缀已映射），执行受 194 环境阻塞。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
