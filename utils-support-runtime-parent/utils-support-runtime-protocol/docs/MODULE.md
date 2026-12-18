模块：utils-support-runtime-protocol｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-runtime-parent/utils-support-runtime-protocol｜构建：pom.xml｜最后更新：2026-12-17

## 1. 模块说明

- 一句话定位：运行时协议抽象：Endpoint/Protocol/Software/EndpointKind/SpanKind/Direction/StatusCode/TransmissionRecord/Span/Trace 等值对象与枚举，供所有 APM Handler 共享。（utils-support-runtime-protocol，utils-support-parent-starter/utils-support-runtime-parent/utils-support-runtime-protocol）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：无 Spring 装配入口（纯库；依据：无 AutoConfiguration.imports、无 @SpringBootApplication）
- 协作契约：提供 SPI：无；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：`SkyWalkingPropagator` 的 `traceId/spanId/segmentId` 统一取 trace 门户 `TraceFlow` 上下文，本模块不自造 ID（依赖 `utils-support-trace-starter`）；`RuntimeSpy` 存在时优先用其当前上下文，缺失回落门户。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 公开 API 包 com.chua.runtime.protocol | 支持 | 源码包 com.chua.runtime.protocol（11 个 Java 文件）；无端点、无 SPI 索引 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| 无 | - | - | utils-support-runtime-protocol | 不支持 | 扫描依据：META-INF/extensions 索引 0 条、@Spi 命中 0 处（无 @Spi 登记）、ServiceProvider.of 命中 0 处；本模块无 SPI 提供与消费 |

## 4. 任务：已完成

- ~~全仓 `Class.forName` 收口到 `ReflectUtils`~~（2026-12-17，证据：本模块 2 处改为 `ReflectUtils.loadClass(...)`（`SkyWalkingPropagator` 恢复链路上下文的两处类型解析），保留 `ClassNotFoundException` 语义；`mvn -o -q compile -Dmaven.test.skip=true` EXIT=0；BOM=0/严格 UTF-8/U+FFFD=0）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~接入 trace 门户：`SkyWalkingPropagator.inject()` 的 traceId/spanId/segmentId 改取 `TraceFlow` 上下文，删除自带 UUID 生成器（`generateTraceId`/`generateSpanId`）~~（2026-12-17，证据：pom 增加 `utils-support-trace-starter`；`mvn -o -q -pl utils-support-runtime-parent/utils-support-runtime-protocol compile` EXIT=0；`mvn -o -q compile -f utils-support-runtime-parent/pom.xml` EXIT=0；探针 `temp/trace-portal-wiring/RuntimeProtocolTraceProbe`：attach 后 sw8 往返 `TRACE_ID_MATCH=true` / `SPAN_ID_MATCH=true`，无上下文时仍产出 32/16 位 ID）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：com.chua.runtime.protocol
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 2 个内部模块（common-starter + trace-starter）；sw8 传播的 ID 全部来自门户，不再有本模块自造 ID
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
