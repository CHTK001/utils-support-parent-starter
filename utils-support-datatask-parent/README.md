# utils-support-datatask-parent

任务执行、数据同步、搜索聚合与行为分析的 Maven 聚合模块，版本 `4.0.0.51`，使用 JDK 25。应用安装具体 jar；父 POM 自身不启动调度器或采集服务。

## 模块目录

| 模块 README | 主要能力与入口 |
|---|---|
| [flow](utils-support-flow-starter/README.md) | 流程编排引擎（`FlowEngine`、流程实例与快照、内存存储；纯 Java，不含 Spring/REST） |
| [retry](utils-support-retry-starter/README.md) | Guava Retryer 实现的重试 SPI |
| [quartz](utils-support-quartz-starter/README.md) | Quartz 调度 SPI |
| [datasync-agent](utils-support-datasync-agent-starter/README.md) | Agent Source/Sink、同步传输及接入端 |
| [datasync](utils-support-datasync-starter/README.md) | 服务端 Mapping、执行器、调度和 Agent 管理 |
| [datasearch](utils-support-datasearch-starter/README.md) | 视频/音乐、天气/地理、技能/插件/MCP 目录、AI 用量解析与模型目录；可选 `/datasearch/**` REST 过滤器 |
| [ueba](utils-support-ueba-starter/README.md) | IP 异常、行为序列与语义解释管线 |

## 安装与选择

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-retry-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

单进程批处理参见 common-starter `CollapseFlow`（门面与其内置默认实现均在 [common](../utils-support-core-parent/utils-support-common-starter/README.md)，`collapse` SPI 名不变）的分组/批量执行示例；跨节点同步按 datasync 服务端与 agent 两侧配置，并选择相同传输协议。数据湖管线、Sink 与订阅属于 [datalake](../utils-support-datalake-parent/README.md)，不由 datasync 代替。

datasearch 的外部网站/API 各有真实可用性限制；UEBA 推理需要其 README 指定的模型，安装依赖不能代替准备这些资源。

仓库根构建：`mvn -pl utils-support-datatask-parent -am compile -DskipTests`。返回 [完整目录](../README.md)。
