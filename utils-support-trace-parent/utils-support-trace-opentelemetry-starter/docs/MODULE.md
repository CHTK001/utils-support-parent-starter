模块：utils-support-trace-opentelemetry-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-trace-parent/utils-support-trace-opentelemetry-starter｜构建：pom.xml｜最后更新：2026-12-16

# utils-support-trace-opentelemetry-starter

## 1. 模块说明

- 定位：追踪数据来源 `opentelemetry`（别名 `otel` / `opnl`）——读 `Span.current().getSpanContext()`。
- 依赖方向：本模块 → `utils-support-trace-starter`；`opentelemetry-api` 为 **provided**（契约型依赖，运行时由宿主 APM 提供）。
- 边界：只读链路上下文；OTLP 导出与 Spring 配置归 `utils-support-opentelemetry-starter` / `spring-support-logger-opentelemetry-starter`。
- 装配入口：SPI 索引 `META-INF/extensions/com.chua.common.support.trace.TraceSource`。
- 协作契约：`TraceSource`。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
|---|---|---|
| API 存在性探测（未装配即不可用） | 支持 | `available()`（反射探测类，不加载 API）+ 静态三态缓存 |
| 活动 Span 的 traceId/spanId/sampled 读取 | 支持 | `OtelTraceSourcePortalTest` 用真实 OTel API 注入 `Context.root().with(Span.wrap(...))` 断言（3/3） |
| 无活动 Span 返回 null | 支持 | 同上门户测试 |
| `segmentId` 恒为 null | 支持 | 同上门户测试（OTel 无 segment 概念，不伪造） |
| 写回（inject） | 不支持 | 需要 SDK 才能建 Span，本模块只读 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
|---|---|---|---|---|---|
| `com.chua.common.support.trace.TraceSource` | opentelemetry / otel / opnl | `OtelTraceSource` | 本模块 | 支持 | 索引登记 + `OtelTraceSourcePortalTest` 3/3（真实 API） |

## 4. 任务：已完成

- ~~从 `utils-support-opentelemetry-starter` 下沉链路上下文读取，删除重复实现 `OtelTraceContextProvider` 及其索引/测试~~（2026-12-16，证据：middleware 与 spring logger-otel 均 `mvn -o -q compile` EXIT=0）
- ~~补齐门户测试（旧实现测试删除后的覆盖缺口）~~（2026-12-16，证据：`OtelTraceSourcePortalTest` 3 run / 0 fail / 0 error；@Test 3 = Tests run 3）

## 5. 任务：进行中

- （无）

## 6. 任务：未完成

- 真实 OTel SDK 导出链路（`utils-support-opentelemetry-starter` 的 OTLP 导出 + 本来源）联调未实测，只有 API 级注入验证。

## 7. 上下文说明（大任务后必更新）

- **不要用 `ReflectUtils` 反射读 OTel**：`ReflectUtils` 按 `MethodType.methodType(returnType, paramTypes)` 查句柄，静态接口方法 `Span.current()` 用 `Object.class` 做返回类型恒查不到（2026-12-16 实测返回 null，测试先红后改）。本模块因此改为直接调用 API + `provided` 作用域，与「契约型 provided」口径一致。
- `available()` 只用反射探测 `io.opentelemetry.api.trace.Span` 是否存在，保证未装配 APM 时类不解析、不抛 `NoClassDefFoundError`。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
