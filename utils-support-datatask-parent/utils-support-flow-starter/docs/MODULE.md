模块：utils-support-flow-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datatask-parent/utils-support-flow-starter｜构建：pom.xml｜最后更新：2026-12-24

## 1. 模块说明

- 一句话定位：流程编排实现层（L2）——在 common 的 `task/flow` 契约之上提供可执行的 Flow 引擎（`FlowEngine` / `DefaultFlow` / `DefaultFlowGraph` / `DefaultFlowInstance`）、6 类本地内置节点 + common 的 `LazyFlowNode`（type=`lazyAggregate`）与内存存储；**纯 Java，不含 Spring 与 REST**（utils-support-parent-starter/utils-support-datatask-parent/utils-support-flow-starter）。
- 依赖方向：上游（本模块依赖）`utils-support-common-starter`（Flow 契约 + `task/pipeline` 执行内核）；下游（依赖本模块）——目前仓库内 0 个 POM/源码消费方，属「装上才生效」的扩展模块。
- 边界：归本模块 = 引擎实现、节点原型注册表驱动的执行、内存 `FlowDefinitionStore` / `FlowSnapshotStore` / `FlowInstanceRegistry`；不归本模块 = 契约定义（common 的 `com.chua.common.support.task.flow`）、领域节点（如 crawler 的 `SpiderFlowNode`）、持久化实现与 HTTP 入口（宿主自建）。
- 装配入口：无 Spring 装配入口（无 `META-INF/spring/`、无 `@Configuration`、POM 零 Spring 依赖；依据：`pom.xml` 仅声明 common-starter，`规则.md` §8.1 只允许两个 utils 桥接模块依赖 Spring）。
- 协作契约：提供 SPI：无；消费 SPI：无（`META-INF/extensions` 索引 0 条、`@Spi` 命中 0 处、`ServiceProvider.of` 命中 0 处）。
- 协作契约（与相邻模块）：节点类型走程序式注册表 `FlowNodeRegistry`（`FlowEngine` 惰性注册 6 个本地节点原型 + common 的 `LazyFlowNode` 共 7 个内置原型），领域模块实现 common 的 `FlowNode` 契约即可参与编排，不反向依赖本模块。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 引擎入口 FlowEngine（创建 / JSON 解析 / 校验 / 一键执行 / 节点类型清单） | 支持 | src/main/java/com/chua/flow/support/FlowEngine.java（`createFlow` / `parseJson` / `validate` / `runOnce` / `listNodeTypes`） |
| 内置 7 类节点（start / end / condition / transform / log / httpCall / lazyAggregate） | 支持 | src/main/java/com/chua/flow/support/node/（6 个本地实现）+ common 的 `LazyFlowNode`；`FlowEngine.ensureBuiltInRegistered()` 注册原型；`FlowLazyAggregateNodeTest` 1/1（JSON 流程端到端执行） |
| 链式图 DSL 与执行语义（顺序边 / true-false 分支 / 显式跳转 / 挂起恢复 / 死循环防护） | 支持 | DefaultFlow*.java；`FlowEngine` javadoc 示例 |
| 流程定义 JSON 导入导出 | 支持 | `Flow` 的 `exportJson()` / `importJson(String)`，序列化由 common 的 `FlowJson` 承担 |
| 内存存储（定义 / 快照 / 实例注册中心） | 支持 | store/MemoryFlowDefinitionStore.java、MemoryFlowSnapshotStore.java、FlowInstanceRegistry.java |
| HTTP / REST 端点（原 `/flow` 9 个端点与 Spring 自动装配） | 不支持 | 2026-12-18 移除 `config/FlowController` 与 `config/FlowAutoConfiguration`；原因：utils 层禁止 Spring 依赖（`规则.md` §8.1），且全仓零消费方。需要端点时由宿主自建 Controller |
| 数据库 / 文件持久化、跨进程实例恢复 | 不支持 | 无实现；`FlowDefinitionStore` / `FlowSnapshotStore` 接口留着，由业务注入（见 README §10） |
| GraalVM native-image 元数据 | 支持 | src/main/resources/META-INF/native-image/com.chua/utils-support-flow-starter/{reflect,resource}-config.json（17 个类型） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| 无 | - | - | utils-support-flow-starter | 不支持 | 扫描依据：META-INF/extensions 索引 0 条、@Spi 命中 0 处（无 @Spi 登记）、ServiceProvider.of 命中 0 处；本模块无 SPI 提供与消费 |

## 4. 任务：已完成

- ~~Flow 接入 Lazy 聚合任务节点（type=`lazyAggregate`）~~（2026-12-24，证据：`FlowEngine.ensureBuiltInRegistered()` 注册 common 的 `LazyFlowNode` 原型；新增 `FlowLazyAggregateNodeTest` 1/1——`start → lazyAggregate → end` JSON 流程图经 `FlowEngine.parseJson` 真实执行（props `plugin=barrier-gate`、`windowMillis=100`、`inputAttribute=records`、`outputAttribute=out`），运行参数经上下文属性读取、聚合输出写入当前数据与 `out` 属性；按 JUnit 功能结论口径移除单独的节点类型/schema 元数据用例；`mvn -o -f utils-support-parent-starter/pom.xml -pl utils-support-core-parent/utils-support-common-starter,utils-support-datatask-parent/utils-support-flow-starter test -Dtest=LazyTaskPortalTest,LazyTaskIntegrationTest,FlowLazyAggregateNodeTest -Dmaven.test.skip=false -DskipTests=false` 结果 common 10/10 + flow 1/1，BUILD SUCCESS；文件 BOM=0/FFFD=0）
- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~摘除 Spring 依赖与 REST 层~~（2026-12-18，证据：删除 `config/FlowController`、`config/FlowAutoConfiguration`、`META-INF/spring/*.imports`；`pom.xml` 去掉 `spring-boot-autoconfigure`/`spring-web`/`spring-context`；`reflect-config.json` 17 条、`resource-config.json` includes 为空；`mvn -o -pl utils-support-datatask-parent/utils-support-flow-starter clean compile` BUILD SUCCESS，编译 17 个源文件；README/架构图/能力矩阵同步改口径）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 无测试源码目录（`src/test` 不存在）；若后续补门户测试，按全局「一能力一个门户测试类」口径挂 `FlowEngine` 入口。
  - 2026-12-24 更新：已新增门户测试 `FlowLazyAggregateNodeTest`（1/1，`FlowEngine` 入口，JSON 流程执行 `lazyAggregate`），其余节点类型仍待补测试。
- 模块迁入 datatask-parent 后，根仓 README 与 docs/capability-matrix.md 的条目已改口径，但全仓无实际消费方，是否需要被某个宿主装配尚未定。

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`FlowEngine`（唯一门面，静态方法）；实现 `DefaultFlow` / `DefaultFlowGraph` / `DefaultFlowInstance` / `DefaultFlowContext`；节点 `node/*FlowNode`；存储 `store/*`。
- 当前有效口径：**utils 层禁止 Spring**（`规则.md` §8.1，仅 `utils-support-spring-starter` / `utils-support-springboot-starter` 例外）。本模块 2026-12-18 前自带 `FlowController` + `FlowAutoConfiguration` + `META-INF/spring/...imports`，属该条点名的存量技术债，已连同三个 Spring 依赖一起删除；不要再把 Controller/自动装配加回 utils 侧，需要 HTTP 接入就在 spring 仓新建 starter。
- 易踩坑：① `FlowEngine` 的内置节点是「惰性注册」，直接调 `FlowNodeRegistry.exists(...)` 而不先触发引擎可能拿到 false；② 节点以实例加入流程（`addNode`），JSON 导入才走 `FlowNodeRegistry.createNode(type)` 克隆原型，未注册类型抛 `FlowException`；③ `docs/架构图.md` 的早期版本还写着 `@FlowNode`/SPI 加载节点，现行实现是程序式注册表，改动时以源码为准。
- 最近一次大任务结论：2026-12-24 在 `FlowEngine.ensureBuiltInRegistered()` 注册 common 的 `LazyFlowNode`（type=`lazyAggregate`）作为内置节点，JSON 流程编排可直接使用；新增门户测试 `FlowLazyAggregateNodeTest` 1/1（JSON 流程端到端执行 lazyAggregate）。2026-12-18 摘除 Spring 与 REST 层（零消费方），模块回到「纯 Java 引擎实现」定位。
- Lazy 聚合节点口径：props 按 `LazyAggregationConfig.fromMap` 解析（`plugin`/`converter`/`windowMillis`/`windowMs`/`window`（支持 `500ms`/`2s`）/`maxRecords`/`inputNode`/`inputAttribute`/`outputAttribute`）；输入默认取上下文当前数据，配置 `inputAttribute` 时取上下文属性（流程 `run(params)` 的入参写入属性，不是 data）；输出写回 `context.setData(records)` 供下游消费。JSON 边的 `label` 需显式给空串或条件标签（缺 label 反序列化为 null 不会被识别为顺序边）。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
