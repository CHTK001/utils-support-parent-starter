模块：utils-support-trace-mdc-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-trace-parent/utils-support-trace-mdc-starter｜构建：pom.xml｜最后更新：2026-12-16

# utils-support-trace-mdc-starter

## 1. 模块说明

- 定位：追踪数据来源 `mdc`——把门户上下文读写到 SLF4J MDC，供日志模板直接取用。
- 依赖方向：本模块 → `utils-support-trace-starter`（契约）+ `slf4j-api`；不绑定任何日志实现。
- 边界：只做 MDC 读写，不做采集/存储；日志业务仍归 `spring-support-logger-starter`。
- 装配入口：SPI 索引 `META-INF/extensions/com.chua.common.support.trace.TraceSource`。
- 协作契约：`TraceSource`（`name/available/current/inject/clear`）。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
|---|---|---|
| 写入 `traceId` / `spanId` / `segmentId` 到 MDC | 支持 | `MdcTraceSource.inject`；`segmentId` 为空时移除该键 |
| 从 MDC 读取上下文 | 支持 | `MdcTraceSource.current`；traceId 缺失返回 null，spanId 缺失回落 traceId |
| 清除 MDC 三个键 | 支持 | `MdcTraceSource.clear` |
| 日志实现无绑定时降级 | 支持 | NOP MDC 写入被忽略、不抛错；`available()` 用 try/catch 包住 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
|---|---|---|---|---|---|
| `com.chua.common.support.trace.TraceSource` | mdc | `MdcTraceSource` | 本模块 | 支持 | 索引文件 + `TraceFlow.sources()` 可见（宿主装配本模块时） |

## 4. 任务：已完成

- ~~新建 MDC 数据来源并登记索引~~（2026-12-16，证据：`utils-support-trace-parent` 聚合编译 EXIT=0；trace-starter 探针 27/27 覆盖 `flow` 与 MDC 类路径共存）

## 5. 任务：进行中

- （无）

## 6. 任务：未完成

- 键名可配置化未做（当前固定 `traceId` / `spanId` / `segmentId`）。

## 7. 上下文说明（大任务后必更新）

- 宿主若把门户上下文放进 MDC（`TraceFlow.attach` 会调用本实现），日志 pattern 可直接用 `%X{traceId}`。
- 与 `spring-support-logger-starter` 的 `skywalkingTraceId` / `otelTraceId` 是**不同键**：那两条由 logger 自己写，用于事件存储按来源聚合。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
