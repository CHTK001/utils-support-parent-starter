模块：utils-support-cloud-parent｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-cloud-parent｜构建：pom.xml｜最后更新：2026-12-16

## 1. 模块说明

- 一句话定位：云服务集成父模块：阿里云、腾讯云、华为云、AWS、AI 大模型等（utils-support-cloud-parent，utils-support-parent-starter/utils-support-cloud-parent）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：无 Spring 装配入口（纯库；依据：无 AutoConfiguration.imports、无 @SpringBootApplication）
- 协作契约：提供 SPI：无；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 聚合子模块 utils-support-amazon-starter | 支持 | 构建清单 modules/workspaces：utils-support-amazon-starter |
| 聚合子模块 utils-support-baidu-starter | 支持 | 构建清单 modules/workspaces：utils-support-baidu-starter |
| 聚合子模块 utils-support-claude-starter | 支持 | 构建清单 modules/workspaces：utils-support-claude-starter |
| 聚合子模块 utils-support-cloudflare-starter | 支持 | 构建清单 modules/workspaces：utils-support-cloudflare-starter |
| 聚合子模块 utils-support-dingding-starter | 支持 | 构建清单 modules/workspaces：utils-support-dingding-starter |
| 聚合子模块 utils-support-feishu-starter | 支持 | 构建清单 modules/workspaces：utils-support-feishu-starter |
| 聚合子模块 utils-support-qq-starter | 支持 | 构建清单 modules/workspaces：utils-support-qq-starter |
| 聚合子模块 utils-support-doubao-starter | 支持 | 构建清单 modules/workspaces：utils-support-doubao-starter |
| 聚合子模块 utils-support-google-starter | 支持 | 构建清单 modules/workspaces：utils-support-google-starter |
| 聚合子模块 utils-support-huawei-starter | 支持 | 构建清单 modules/workspaces：utils-support-huawei-starter |
| 聚合子模块 utils-support-microsoft-starter | 支持 | 构建清单 modules/workspaces：utils-support-microsoft-starter |
| 聚合子模块 utils-support-qiniu-starter | 支持 | 构建清单 modules/workspaces：utils-support-qiniu-starter |
| 聚合子模块 utils-support-huggingface-starter | 支持 | 构建清单 modules/workspaces：utils-support-huggingface-starter |
| 聚合子模块 utils-support-modelscope-starter | 支持 | 构建清单 modules/workspaces：utils-support-modelscope-starter |
| 聚合子模块 utils-support-hunyuan-starter | 支持 | 构建清单 modules/workspaces：utils-support-hunyuan-starter |
| 聚合子模块 utils-support-sms-starter | 支持 | 构建清单 modules/workspaces：utils-support-sms-starter |
| 聚合子模块 utils-support-xunfei-starter | 支持 | 构建清单 modules/workspaces：utils-support-xunfei-starter |
| 聚合子模块 utils-support-zai-starter | 支持 | 构建清单 modules/workspaces：utils-support-zai-starter |
| 聚合子模块 utils-support-zhipu-starter | 支持 | 构建清单 modules/workspaces：utils-support-zhipu-starter |
| 聚合子模块 utils-support-ilink-starter | 支持 | 构建清单 modules/workspaces：utils-support-ilink-starter |
| 聚合子模块 utils-support-alibaba-starter | 支持 | 构建清单 modules/workspaces：utils-support-alibaba-starter |
| 聚合子模块 utils-support-openai-starter | 支持 | 构建清单 modules/workspaces：utils-support-openai-starter |
| 聚合子模块 utils-support-mosi-starter | 支持 | 构建清单 modules/workspaces：utils-support-mosi-starter |
| 聚合子模块 utils-support-liblib-starter | 支持 | 构建清单 modules/workspaces：utils-support-liblib-starter |
| 聚合子模块 utils-support-wechat-starter | 支持 | 构建清单 modules/workspaces：utils-support-wechat-starter |
| 聚合子模块 utils-support-webhook-starter | 支持 | 构建清单 modules/workspaces：utils-support-webhook-starter |
| 聚合子模块 utils-support-whatsapp-starter | 支持 | 构建清单 modules/workspaces：utils-support-whatsapp-starter |
| 聚合子模块 utils-support-bilibili-starter | 支持 | 构建清单 modules/workspaces：utils-support-bilibili-starter |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| 无 | - | - | utils-support-cloud-parent | 不支持 | 扫描依据：META-INF/extensions 索引 0 条、@Spi 命中 0 处（无 @Spi 登记）、ServiceProvider.of 命中 0 处；本模块无 SPI 提供与消费 |

## 4. 任务：已完成

- ~~接纳能力归位模块（duckduckgo / kimi / sinch / email）~~（2026-12-17，证据：4 个模块登记进 `<modules>` 且 `mvn -o -q compile` EXIT=0；README 表格同步）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：未识别到显式入口类（见 §2 扫描范围）
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 0 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
