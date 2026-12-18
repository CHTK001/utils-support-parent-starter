模块：utils-support-opentelemetry-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-middleware-parent/utils-support-opentelemetry-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：OpenTelemetry 可观测性中间件集成模块，提供 Engine 引擎、OpenTelemetryClient 与自动装配（utils-support-opentelemetry-starter，utils-support-parent-starter/utils-support-middleware-parent/utils-support-opentelemetry-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 4 个接口、5 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.apm.OtnlEngine、com.chua.common.support.lang.datasource.engine.Engine、com.chua.common.support.network.server.transfer.TransferConnector、com.chua.common.support.trace.TraceContextProvider；消费 SPI：com.chua.common.support.network.server.transfer.TransferConnector
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.apm.OtnlEngine（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.apm.OtnlEngine 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.datasource.engine.Engine（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.network.server.transfer.TransferConnector（2 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.server.transfer.TransferConnector 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.trace.TraceContextProvider（0 个实现，已下沉 `utils-support-trace-opentelemetry-starter`） | 不支持 | 原索引已删除；链路上下文改由 trace 门户按名 `opentelemetry` 读取 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.apm.OtnlEngine | opentelemetry | com.chua.opentelemetry.support.engine.OpenTelemetryOtnlEngine | utils-support-opentelemetry-starter | 支持 | META-INF/extensions/com.chua.common.support.apm.OtnlEngine 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.engine.Engine | opentelemetry | com.chua.opentelemetry.support.engine.OpenTelemetryEngine | utils-support-opentelemetry-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.server.transfer.TransferConnector | skywalking-11.0 | com.chua.opentelemetry.support.otlp.transfer.SkywalkingLegacyIdsConnector | utils-support-opentelemetry-starter | 支持 | META-INF/extensions/com.chua.common.support.network.server.transfer.TransferConnector 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.server.transfer.TransferConnector | skywalking-10 | com.chua.opentelemetry.support.otlp.transfer.SkywalkingZipkinConnector | utils-support-opentelemetry-starter | 支持 | META-INF/extensions/com.chua.common.support.network.server.transfer.TransferConnector 索引登记；本模块源码含实现类 |
| com.chua.common.support.trace.TraceContextProvider | —（已下沉） | 不再提供：实现迁至 `utils-support-trace-opentelemetry-starter` 的 `OtelTraceSource`（`TraceSource` 契约） | — | 不支持 | 2026-12-16 下沉：旧实现 `OtelTraceContextProvider` 与其索引/测试已删除，消费方改走 `TraceFlow` 门户 |
| com.chua.common.support.network.server.transfer.TransferConnector | - | -（消费） | utils-support-opentelemetry-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-middleware-parent/utils-support-opentelemetry-starter/src/main/java/com/chua/opentelemetry/support/otlp/OtlpLogExporter.java、utils-support-parent-starter/utils-support-middleware-parent/utils-support-opentelemetry-starter/src/main/java/com/chua/opentelemetry/support/otlp/OtlpSpanExporter.java |

## 4. 任务：已完成

- ~~全仓 `Class.forName` 收口到 `ReflectUtils`~~（2026-12-17，证据：本模块 1 处改为 `ReflectUtils.loadClass(...)`（`OpenTelemetryOtnlEngine#version` 探测 SDK 版本），保留 `ClassNotFoundException` 语义；`mvn -o -q compile -Dmaven.test.skip=true` EXIT=0；BOM=0/严格 UTF-8/U+FFFD=0）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：OpenTelemetryEngine、OpenTelemetryOtnlEngine、OtelTraceContextProvider、SkywalkingLegacyIdsConnector、SkywalkingZipkinConnector
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 3 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
