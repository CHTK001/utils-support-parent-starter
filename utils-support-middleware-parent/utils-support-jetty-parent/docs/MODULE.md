模块：utils-support-jetty-parent｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-middleware-parent/utils-support-jetty-parent｜构建：pom.xml｜最后更新：2026-12-18

## 1. 模块说明

- 一句话定位：Jetty 12 容器族聚合父模块，只做聚合与版本托管，不产出代码。
- 依赖方向：上游（`utils-support-middleware-parent`）／下游（宿主或部署壳按需引入 `utils-support-jetty-starter`）。
- 边界：只承载 Jetty 侧容器能力（`WebContainer` / `RuntimeLauncher`，后续 HTTP/3 相关能力同组收敛）；不归属 Servlet 业务、不归属 Spring 装配（装配归宿主）。
- 装配入口：无（`packaging=pom`），只登记 `<modules>`。
- 协作契约（与相邻模块）：与 `utils-support-tomcat-starter`、`utils-support-undertow-starter` 共用 `com.chua.common.support.network.container.*` 契约；版本由本父模块（`jetty.version=12.1.15`）在 `utils-support-middleware-parent` 的 `dependencyManagement` 单源托管。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 聚合子模块 | 支持 | `pom.xml` `<modules>` 唯一子模块 `utils-support-jetty-starter`（容器/启动器 + WebTransport `Server`/`Client`） |
| Jetty 12 版本单源 | 支持 | `utils-support-middleware-parent/pom.xml` 的 `jetty.version` 与 8 条 `dependencyManagement` |
| 禁止 Jetty 11/12 混版 | 支持 | 本父模块 README 声明 + 子模块版本统一 12.1.15 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| 本模块无 SPI 提供与消费 | - | - | utils-support-jetty-parent | 支持 | 聚合 POM 无 `META-INF/` 资源、无 Java 源码；SPI 由子模块 `utils-support-jetty-starter` 提供 |

## 4. 任务：已完成

- ~~新建 Jetty 父模块并接入 `utils-support-middleware-parent`~~（2026-12-18，证据：`utils-support-middleware-parent/pom.xml` 增加 `<module>` 与 `jetty.version`；`mvn compile` 见子模块 §4）

## 5. 任务：进行中

- 无

## 6. 任务：未完成

- WebTransport / HTTP/3 能力未落地（原因：Jetty 12.1 的 HTTP/3 模块无数据报与 WT 流类型，见子模块 §6）

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：无代码；唯一子模块 `utils-support-jetty-starter`（`JettyWebContainer` / `JettyRuntimeLauncher` + `com.chua.jetty.support.webtransport.*` 与 `sidecar/`）。
- 当前有效口径：Jetty 12.1（ee10 / jakarta.servlet 6）独立成父模块，避免与 guacamole 的 Jetty 11（javax.servlet）在同 classpath 混版。
- 易踩坑：父模块的 `dependencyManagement` 会覆盖根 POM 对 `jetty-servlet` / `jetty-webapp`（11.x）的托管，只对本子树生效；不要把 Jetty 11 的 `jetty-servlet` 与本模块混用。
- 最近一次大任务结论：2026-12-18 新增 Jetty 父模块与 Jetty WebContainer / RuntimeLauncher，编译通过；运行时未实测。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
