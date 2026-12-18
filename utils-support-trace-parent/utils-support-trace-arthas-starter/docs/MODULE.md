模块：utils-support-trace-arthas-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-trace-parent/utils-support-trace-arthas-starter｜构建：pom.xml｜最后更新：2026-12-16

# utils-support-trace-arthas-starter

## 1. 模块说明

- 定位：追踪数据来源 `arthas`——Arthas 核心类存在时才可用，依次尝试「反射候选上下文类 → MDC → 系统属性」。
- 依赖方向：本模块 → `utils-support-trace-starter` + `slf4j-api`；不依赖 Arthas 制品。
- 边界：只读取链路标识；Arthas 诊断输出转 Span 树的解析仍归 `spring-support-logger-arthas-starter`（那是日志/诊断域，不是 trace 上下文）。
- 装配入口：SPI 索引 `META-INF/extensions/com.chua.common.support.trace.TraceSource`。
- 协作契约：`TraceSource`。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
|---|---|---|
| 按核心类存在与否判可用 | 支持 | `available()` 探测 `com.taobao.arthas.core.shell.ShellServer` |
| 反射候选上下文类读取 traceId/spanId | 未实测 | 需要实际 Arthas 定制版提供该类；本机未安装 Arthas |
| MDC / 系统属性（`arthas.traceId`/`arthas.spanId`）回退 | 支持 | `current()` 回退分支；与 `trace-mdc` 同一 MDC 键 |
| 写回（inject） | 不支持 | Arthas 无公开写接口，`inject` 用默认实现返回 false |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
|---|---|---|---|---|---|
| `com.chua.common.support.trace.TraceSource` | arthas | `ArthasTraceSource` | 本模块 | 未实测 | 索引登记齐；真实 Arthas 环境未验证，反射候选类是否存在于特定发行版未知 |

## 4. 任务：已完成

- ~~新建 Arthas 数据来源（核心类探测 + MDC/系统属性回退）并登记索引~~（2026-12-16，证据：聚合编译 EXIT=0）

## 5. 任务：进行中

- （无）

## 6. 任务：未完成

- 真实 Arthas 环境验证（需要能加载 `com.taobao.arthas.core.*` 的进程）；未验证前不得标「支持」。

## 7. 上下文说明（大任务后必更新）

- 反射调用必须给**精确声明返回类型**（`String.class`）：`ReflectUtils` 用 `MethodType.methodType(returnType, paramTypes)` 查句柄，传 `Object.class` 恒查不到（2026-12-16 实测）。
- 若 Arthas 未来提供稳定 traceId API，改这里即可，不要在其他模块再实现一份。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
