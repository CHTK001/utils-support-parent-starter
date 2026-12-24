模块：utils-support-datasync-agent-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasync-agent-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：DataSync Agent：Source/Sink 定义与传输协议实现（utils-support-datasync-agent-starter，utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasync-agent-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：无 Spring 装配入口（纯库；依据：无 AutoConfiguration.imports、无 @SpringBootApplication）
- 协作契约：提供 SPI：无；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 公开 API 包 com.chua.datasync.agent.support | 支持 | 源码包 com.chua.datasync.agent.support（7 个 Java 文件）；无端点、无 SPI 索引 |
| 公开 API 包 com.chua.datasync.agent.support.source | 支持 | 源码包 com.chua.datasync.agent.support.source（4 个 Java 文件）；无端点、无 SPI 索引 |
| 公开 API 包 com.chua.datasync.agent.support.sink | 支持 | 源码包 com.chua.datasync.agent.support.sink（4 个 Java 文件）；无端点、无 SPI 索引 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| 无 | - | - | utils-support-datasync-agent-starter | 不支持 | 扫描依据：META-INF/extensions 索引 0 条、@Spi 命中 0 处（无 @Spi 登记）、ServiceProvider.of 命中 0 处；本模块无 SPI 提供与消费 |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~修正 DataSyncAgent 门户测试的模块边界~~（2026-12-24，证据：基础 datasync agent 只验证本模块的 DEFAULTHTTP/DEFAULTWEBSOCKET；MetricsDataSyncAgent 属独立 runtime metrics starter，不反向并入基础模块；`DataSyncAgentTest` 2/2，`BUILD SUCCESS`）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：com.chua.datasync.agent.support、com.chua.datasync.agent.support.sink、com.chua.datasync.agent.support.source
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 2 个内部模块
- 易踩坑：`MetricsDataSyncAgent` 位于 `utils-support-metrics-starter`，基础 datasync agent 不提供 METRICS SPI；基础门户测试不能假定 sibling starter 已在 classpath。
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
