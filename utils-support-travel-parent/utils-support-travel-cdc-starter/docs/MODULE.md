模块：utils-support-travel-cdc-starter｜仓库：utils-support-parent-starter｜路径：utils-support-travel-parent/utils-support-travel-cdc-starter｜构建：pom.xml｜最后更新：2026-12-17

## 1. 模块说明

时间回溯的**变更捕获实现**：实现 `ChangeCapture` 的 `cdc` 别名，经 `CdcEngine` 门户订阅源端变更并归一化为 `TimeRawRecord`。

- **依赖方向**：`utils-support-travel-starter`（记录模型/门户/差异）+ `common`（`CdcEngine` 契约，传递获得）；不依赖任何数据库驱动或 Spring。
- **边界**：只做「捕获 + 归一化 + 位点」，不落库、不清理、不治理；落库由调用方组合 `TimeRawEngine`，启停编排与权限归 spring 装配层。
- **装配入口**：`META-INF/extensions/com.chua.travel.spi.ChangeCapture`（`cdc=...`）；取用 `ServiceProvider.of(ChangeCapture.class).getNewExtension("cdc")`（有状态，必须新建实例）。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 协议解析（jdbc:mysql/postgresql/sqlserver、redis://、文件路径） | 支持 | `CdcChangeCapture#protocolOf` |
| 按协议路由到 CdcEngine 实现 | 支持 | `#find` 遍历 SPI 扩展并按 `supports(protocol)` 命中；取不到明确抛错 |
| 事件归一化（行像 + 逐列差异 + 主键指纹） | 支持 | `#toRecord` + `RowDiffer`；`mvn -o -q install -f ...` EXIT=0 |
| 位点回读 | 支持 | `#position`（引擎位点为空时保留上次值） |
| 行级 TTL | 支持 | `ttlMillis > 0` 时 `expireAt = now + ttl` |
| 真实数据库订阅链路 | 未实测 | 需宿主编排 + 对应 CdcEngine 实现（Debezium/Redis/File）与真实源库 |
| JDBC 轮询比对兜底（jdbc-diff） | 支持 | `JdbcDiffCapture`（真实 H2：首轮基线 + INSERT/UPDATE/DELETE + 停止后不再产事件，1/1） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| `com.chua.travel.spi.ChangeCapture` | `cdc` | `CdcChangeCapture` | 本模块 | 支持 | `META-INF/extensions/com.chua.travel.spi.ChangeCapture` |
| `com.chua.travel.spi.ChangeCapture` | `jdbc-diff` | `JdbcDiffCapture` | 本模块 | 支持 | 同一索引；真实 H2 轮询比对测试 1/1 |
| `com.chua.common.support.lang.datasource.engine.cdc.CdcEngine`（消费） | `mysql` / `postgresql` / `sqlserver` / `redis` / `file` | DebeziumCdcEngine / RedisCdcEngine / FileCdcEngine | 既有模块 | 支持 | `ServiceProvider.of(CdcEngine.class).getExtensions()` 按协议名路由 |

## 4. 任务：已完成

- ~~建立 CDC 捕获实现（CdcEngine 门户消费 + 归一化 + 位点）~~（2026-12-17，证据：`mvn -o -q install -f utils-support-travel-parent/utils-support-travel-cdc-starter/pom.xml` EXIT=0）
- ~~JDBC 轮询比对兜底（jdbc-diff：基线 + 增删改 + 停止）~~（2026-12-17，证据：`JdbcDiffCapturePortalTest` 真实 H2 `Tests run: 1, Failures: 0, Errors: 0`）

## 5. 任务：进行中

- 无（spring 侧已提供 `/v2/travel/captures/**` 启停端点，见 `spring-support-travel-starter` §4）。

## 6. 任务：未完成

- 真实链路验收：MySQL binlog / PostgreSQL WAL / SQL Server CDC 各一条，断言「源表写入 → travel 记录可回溯」，需要真实源库与对应引擎实现。
- 去重：位点相同的重放事件由调用方按 `sourceId + position` 幂等消费，本模块只透传。

## 7. 上下文说明（大任务后必更新）

- 本模块只有一个类 `CdcChangeCapture`；协议路由完全靠 `CdcEngine.supports(protocol)`，不写产品分支。
- `getExtension` 会复用有状态实例，取捕获实现一律用 `getNewExtension("cdc")`。
- 失败语义：启动失败抛异常；回调内抛异常由引擎视为消费失败、不推进位点（至少一次）。
- 全局规则 §10：SPI 只指 `ServiceProvider`，索引在 `META-INF/extensions`，不新增 `META-INF/services`。
