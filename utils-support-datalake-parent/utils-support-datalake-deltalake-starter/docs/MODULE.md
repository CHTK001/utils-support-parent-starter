模块：utils-support-datalake-deltalake-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datalake-parent/utils-support-datalake-deltalake-starter｜构建：pom.xml｜最后更新：2026-12-16

## 1. 模块说明

- 一句话定位：deltaLake 数据历史版本与时间旅行存储门户（append-only 事件日志 + 配置版本），经 SPI 对外提供 `DeltaHistoryStore`。
- 依赖方向：上游依赖 `utils-support-common-starter`（`ShardKey`/`ShardRule` 契约与 `ServiceProvider` 门户）与 `utils-support-datalake-sink-starter`（`DataEnvelope`/`DataSink` 契约）；运行期经 `Engine` 分片契约落库，下游为 `spring-support-delta-lake-starter` 与数据湖内部历史留痕。
- 边界：归属事件留痕、位点/时刻/区间读、管线配置版本；不归管线编排与订阅分发（`spring-support-datalake-starter`）、不归 Engine 分片实现（`utils-support-datasource-starter`）。
- 装配入口：SPI 索引 `META-INF/extensions/com.chua.datalake.support.spi.history.DeltaHistoryStore`；Spring 层经 `DeltaLakeHistoryAutoConfiguration` 装配端点 `/v2/delta-history/**`。
- 协作契约：调用方经 `ServiceProvider.of(DeltaHistoryStore.class).getExtension("jdbc")` 取门户，`append/asOfSeq/asOfTime/readRange/configVersions` 使用；数据源经 `withDataSource` 实现接线注入。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 事件留痕（append-only + 全局单调 seq） | 支持 | `DeltaHistoryStoreTest#appendAssignsMonotonicSeqAndTimeTravelReadsBack`（2026-12-13，4/4） |
| 按位点时间旅行（seq ≤ N） | 支持 | 同上；194 实测 `as-of-seq/3` 回 3 条 |
| 按时刻时间旅行（受理时刻 ≤ T） | 支持 | 同上（2026-12-12T10:00 命中 2 条）；194 实测 `as-of-time?asOf=2026-12-12T18:00:00` 回 seq 1 |
| 时间窗与位点窗区间读 | 支持 | `DeltaHistoryStoreTest`；194 `range?to=2026-12-13T00:00:00` 回 9 条 |
| 管线配置版本追加不覆盖 | 支持 | `DeltaHistoryStoreTest#configVersionsAppendWithoutOverwrite` |
| 跨天分片开放区间读 | 支持 | `DeltaHistoryStoreTest#openRangeReadsAcrossDayShardsAfterRollover`；Engine `readShards` 开放端扫已存分片 |
| HTTP 端点与前端历史页 | 降级 | 端点 `/v2/delta-history/**` 已上线 194；前端历史页已登录态激活并回读总览（2026-12-14 截图 `07-数据历史.png`），表格行渲染未实测（动态模块加载失败，见验收报告 §8.2） |
| 分页区间读（`/range-page`） | 支持 | `DeltaHistoryStoreTest#rangePageAndShardStats`（2026-12-14，5/5）；Spring 控制器 `rangePage` 透传分页参数 |
| 区间 CSV 导出（`/export`） | 支持 | `DeltaHistoryController#exportCsv`（与区间读同窗、BOM 头）；前端 `deltaExportCsvBlob` 带令牌取 blob |
| 分片盘点（`/shards`） | 支持 | `DeltaHistoryStoreTest#rangePageAndShardStats` 校验当日分片行数与时刻跨度；控制器 `shards` 只读 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| `com.chua.datalake.support.spi.history.DeltaHistoryStore` | jdbc | `JdbcDeltaHistoryStore` | 本模块 | 支持 | `META-INF/extensions` 索引；`DeltaHistoryStoreTest` 经 SPI 取实例 |
| `com.chua.datalake.support.spi.history.DeltaHistoryStore` | （消费）`Engine` | `JdbcEngine` 等 | `utils-support-datasource-starter` | 支持 | 本模块经 `Engine.shardedQuery` 落分片表；`DeltaHistoryStoreTest` H2 实测 |
| `com.chua.datalake.support.sink.DataSink` | history（消费契约） | `HistorySink` | 本模块 | 支持 | `DeltaHistoryStoreTest#historySinkAppendsEnvelopeThroughPortal` |

## 4. 任务：已完成

- ~~README 建设：表结构/时间旅行语义/HistorySink/门户测试逐项说明~~（2026-12-15，证据：README.md 与 `DeltaHistoryStore`/`JdbcDeltaHistoryStore`/`HistorySink`/`DeltaHistoryStoreTest` 源码逐项核对；编码 BOM=0/FFFD=0）

- ~~deltaLake 四层落地（Engine 分片 + utils SPI 门户 + Spring 端点 + 数据湖集成）~~（2026-12-12，证据：194 18196 接口/回放实测；验收报告《数据湖四页面验收》§8）
- ~~按时刻时间旅行恒空修复（Engine 开放区间扫已存分片）~~（2026-12-13，证据：`DeltaHistoryStoreTest` 4/4；194 `as-of-time` 回 seq 1）
- ~~MariaDB 引擎别名兜底（`engineFor` 对 mariadb/mysql 产品名走 `Engine.create("mysql")`）~~（2026-12-15，证据：`DeltaHistoryStoreTest` 5/5；200.200 MariaDB 实际链路切换后 `overview maxSeq=35 total=35`，见验收报告 §8.7）
- ~~三口径分页端点与导出模式收窄（Spring 层）~~（2026-12-15，证据：`DeltaHistoryController` `as-of-*/page` 与 `/export?mode=`；18196 实测分页 total 与导出行数一致，验收报告 §8.8）
- ~~数据湖数据源迁往 192.168.200.200 MariaDB~~（2026-12-15，证据：`datalake-mysql` 六表与源库逐表对账 1/1/30/1/9/26；194 配置切换后 18196 就绪）
- ~~数据历史页面级三口径/分页/详情/导出真点~~（2026-12-15，证据：共享 8848 真点——按位点 3 → 3 行（`共 3 条 · 第 1/1 页`）与 `as-of-seq/3/page` total 3 一致；按时刻 `2026-12-12 18:00:00` → 9 行与 `as-of-time` total 9 一致；区间 35 条翻到第 2/2 页首行 seq 21 与 `range-page` 一致；行详情抽屉显示 seq 21 位点/管线/服务/双时间/载荷/原始；导出 toast「历史事件已导出」。截图 `22`/`23b`/`24`/`26`/`27`/`28`/`29`/`30`，验收报告 §8.9 P3–P9）

## 5. 任务：进行中

- （无；页面级复验已于 2026-12-15 完成，见 §4 与验收报告 §8.9）

## 6. 任务：未完成

- 历史页表格行浏览器断言（已解除：2026-12-15 在共享 8848 完成三口径行数、翻页首行 seq、行详情抽屉与导出真点，留存截图；本条可关闭，仅保留历史记录）
- 分页下推优化（原因：当前分页为门户内存截断，大区间仍全量读；前置：Engine keyset 分页下推与导出流式写）

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：门户 `DeltaHistoryStore`、实现 `JdbcDeltaHistoryStore`、模型 `DeltaEvent/DeltaTimeRange/DeltaConfigVersion`、分片表常量逻辑表 `dl_history_event`；端点在 `spring-support-delta-lake-starter` 的 `DeltaHistoryController`。
- 当前有效口径：append-only 事件日志（不做业务目标快照）；全局单调 `seq`（计数表取号，失败回落进程内）；事件时间与受理时间双时间；分片默认按天 `DAY`（`Asia/Shanghai`），可配 `MONTH/HOUR/NUMBER`（数值只接受整数键）；开放区间扫已存在物理表，精确时间窗由内存过滤收口。
- 易踩坑：`suffixesBetween(null,to)` 以当前片为起点会让过去时刻读空，必须走 Engine 开放端扫表；订阅回放位点须用事件 `seq` 的 `advanceTo`，不能用条数 +1；本地仓 jar 陈旧会伪装成编译/运行错误，先 `mvn -o install` 再跑测试。
- 最近一次大任务结论：deltaLake 四层落地并部署 194:18196；2026-12-15 数据源迁往 192.168.200.200 MariaDB 11 后历史总览仍回 `maxSeq=35 total=35`；Engine 选择口径已补 MariaDB→mysql 兜底，部署壳必须带 mysql 引擎 SPI。
