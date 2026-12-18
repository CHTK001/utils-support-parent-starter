模块：utils-support-trace-skywalking-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-trace-parent/utils-support-trace-skywalking-starter｜构建：pom.xml｜最后更新：2026-12-16

# utils-support-trace-skywalking-starter

## 1. 模块说明

- 定位：追踪数据来源 `skywalking`——反射读取官方 Toolkit 的 `TraceContext.traceId()/segmentId()/spanId()`。
- 依赖方向：本模块 → `utils-support-trace-starter`；不依赖 SkyWalking Agent（`available()` 探测类是否存在）。
- 边界：只读链路上下文；OAP 查询能力仍归 `utils-support-skywalking-starter`（middleware），Spring 装配归 `spring-support-logger-skywalking-starter`。
- 装配入口：SPI 索引 `META-INF/extensions/com.chua.common.support.trace.TraceSource`。
- 协作契约：`TraceSource`。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
|---|---|---|
| Toolkit 存在性探测 | 支持 | `available()` + 静态三态缓存 |
| traceId / spanId / segmentId 读取 | 未实测 | 需宿主挂 SkyWalking Agent；本机无 Agent，反射静态方法路径未验证 |
| 空值归一（spanId 缺失回落 traceId） | 支持 | `current()` 分支 |
| 写回（inject） | 不支持 | Toolkit 无公开写接口 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
|---|---|---|---|---|---|
| `com.chua.common.support.trace.TraceSource` | skywalking | `SkywalkingTraceSource` | 本模块 | 未实测 | 索引登记齐；无 Agent 环境，未取得真实链路 |

## 4. 任务：已完成

- ~~新建 SkyWalking 数据来源；替换 middleware 中重复的 `SkywalkingTraceContextProvider`（已删除其实现与索引）~~（2026-12-16，证据：`utils-support-skywalking-starter` 与 `spring-support-logger-skywalking-starter` 均 `mvn -o -q compile` EXIT=0）

## 5. 任务：进行中

- （无）

## 6. 任务：未完成

- 真实 Agent 链路验证；SkyWalking `TID` 是 base64 形态，跨体系落盘要经 `TraceFlow.converter("base64")`，该组合未实测。

## 7. 上下文说明（大任务后必更新）

- 反射调用必须给**精确声明返回类型**（`String.class` / `int.class`）；`ReflectUtils` 按 `MethodType.methodType(returnType, paramTypes)` 查句柄，`Object.class` 恒查不到（2026-12-16 实测）。
- `segmentId` 是 SkyWalking 独有概念，其它来源留 null，不要伪造。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
