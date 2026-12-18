模块：utils-support-feishu-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-cloud-parent/utils-support-feishu-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：飞书开放平台集成 — Bot 客户端 + 机器人 Webhook 消息推送（utils-support-feishu-starter，utils-support-parent-starter/utils-support-cloud-parent/utils-support-feishu-starter）
- 依赖方向：上游 `utils-support-common-starter`（MessagePush/BotClient 契约）、`com.larksuite.oapi:oapi-sdk`；下游为引入本 starter 的宿主
- 边界：飞书 Bot 与消息推送归本模块；其它 IM 通道（钉钉/QQ/微信）在各自 starter，不在此实现
- 装配入口：SPI 索引 META-INF/extensions 提供 2 个接口、2 条实现登记
- 协作契约：提供 SPI：`com.chua.common.support.ai.bot.BotClient$Factory`（`feishu`）、`com.chua.common.support.task.message.MessagePush`（`feishu`）；消费 SPI：无
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 飞书 Bot 客户端 | 支持 | `FeishuBotClientFactory` + 索引 `com.chua.common.support.ai.bot.BotClient$Factory` |
| 飞书机器人 Webhook 消息推送 | 支持 | `com.chua.feishu.support.message.FeishuMessagePush` + 索引 `com.chua.common.support.task.message.MessagePush`（`feishu`） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.ai.bot.BotClient$Factory | feishu | com.chua.feishu.support.bot.FeishuBotClientFactory | utils-support-feishu-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.bot.BotClient$Factory 索引登记；本模块源码含实现类 |
| com.chua.common.support.task.message.MessagePush | feishu | com.chua.feishu.support.message.FeishuMessagePush | utils-support-feishu-starter | 支持 | META-INF/extensions/com.chua.common.support.task.message.MessagePush 索引登记；本模块源码含实现类（2026-12-17 由 hunyuan 模块迁入） |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~接收混元模块里错位的飞书消息推送实现~~（2026-12-17，证据：`FeishuMessagePush` 迁入 `com.chua.feishu.support.message` + 新增 MessagePush 索引；`mvn -o compile` EXIT=0）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：FeishuBotClientFactory
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 1 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
