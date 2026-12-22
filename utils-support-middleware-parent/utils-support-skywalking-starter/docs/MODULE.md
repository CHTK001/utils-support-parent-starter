模块：utils-support-skywalking-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-middleware-parent/utils-support-skywalking-starter｜构建：pom.xml｜最后更新：2026-12-22

## 1. 模块说明

- 一句话定位：Apache SkyWalking 可观测性集成模块，提供 OAP GraphQL 客户端与 OtnlEngine 引擎实现（不引入 SkyWalking 官方依赖）（utils-support-skywalking-starter，utils-support-parent-starter/utils-support-middleware-parent/utils-support-skywalking-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：AutoConfiguration.imports 1 条（com.chua.skywalking.support.config.SkywalkingAutoConfiguration）；SPI 索引 META-INF/extensions 提供 2 个接口、2 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.apm.OtnlEngine、com.chua.common.support.trace.TraceContextProvider；消费 SPI：OtnlEngine
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.apm.OtnlEngine（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.apm.OtnlEngine 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.trace.TraceContextProvider（0 个实现，已下沉 `utils-support-trace-skywalking-starter`） | 不支持 | 原索引已删除；链路上下文改由 trace 门户按名 `skywalking` 读取 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.apm.OtnlEngine | skywalking | com.chua.skywalking.support.engine.SkywalkingOtnlEngine | utils-support-skywalking-starter | 支持 | META-INF/extensions/com.chua.common.support.apm.OtnlEngine 索引登记；本模块源码含实现类 |
| com.chua.common.support.trace.TraceContextProvider | —（已下沉） | 不再提供：实现迁至 `utils-support-trace-skywalking-starter` 的 `SkywalkingTraceSource`（`TraceSource` 契约） | — | 不支持 | 2026-12-16 下沉：旧实现 `SkywalkingTraceContextProvider` 与其索引已删除，消费方改走 `TraceFlow` 门户 |
| OtnlEngine | - | -（消费） | utils-support-skywalking-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-middleware-parent/utils-support-skywalking-starter/src/main/java/com/chua/skywalking/support/config/SkywalkingAutoConfiguration.java |

## 4. 任务：已完成

- ~~限定文件全文效率与显式 Locale.ROOT 复核~~（2026-12-22，证据：SkywalkingTimes 全文五维审阅；四个格式器显式 Locale.ROOT，可直接复用，本轮不改源码；动态 zone()、解析顺序与结果 Map 保留；`mvn -o -f <本模块>/pom.xml compile -DskipTests -Dmaven.test.skip=true` BUILD SUCCESS（up to date）、真实 EXIT=0；核心 Java 双 Locale 对照 30 项通过、EXIT=0；编码 BOM/NOT_UTF8/FFFD 均为 0。未测 OAP 链路与性能 A/B。）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 三仓全生产源码逐文件效率复核（2026-12-22）：四档 SkyWalking 固定时间格式器提升为类级常量；待完成统一台账与编码证据。

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：SkywalkingOtnlEngine、SkywalkingTraceContextProvider
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 1 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
