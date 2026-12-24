模块：utils-support-datasearch-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter｜构建：pom.xml｜最后更新：2026-12-24

## 1. 模块说明

- 一句话定位：数据搜索模块，提供视频、音乐资源搜索、WebDAV云存储、JDBC元数据、数据同步输入等能力（utils-support-datasearch-starter，utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 3 个接口、12 条实现登记；另有历史索引 META-INF/services/com.chua.common.support.ai.mcp.McpProvider 登记 22 个 MCP 提供商（`ServiceProvider` 同时读取两类来源）
- 协作契约：提供 SPI：com.chua.common.support.ai.chat.pricing.ModelPricingProvider、com.chua.common.support.network.ip.pool.ProxyFetcher、com.chua.common.support.network.server.filter.ServerFilter；消费 SPI：com.chua.common.support.ai.chat.pricing.ModelPricingProvider、com.chua.common.support.datasearch.emoji.spi.EmojiProvider、com.chua.common.support.datasearch.music.spi.MusicSourceProvider、com.chua.common.support.datasearch.pricing.spi.ModelMetricsProvider、com.chua.common.support.datasearch.sms.spi.SmsCodeProvider、com.chua.common.support.datasearch.video.spi.ResourceProvider、EmojiProvider、ModelMetricsProvider 等 11 项
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.ai.chat.pricing.ModelPricingProvider（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.pricing.ModelPricingProvider 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.network.ip.pool.ProxyFetcher（10 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.ip.pool.ProxyFetcher 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.network.server.filter.ServerFilter（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.ai.mcp.McpProvider（22 个实现，含 `fastsh`） | 支持 | META-INF/services/com.chua.common.support.ai.mcp.McpProvider 索引（实现明细见 §3）；`McpProviderTest` 7/7 断言注册数与名称自洽 |
| fastsh 真实 stdio MCP 链路（拉起本机 `fastsh.exe mcp`，工具 `run`/`run_batch`/`session`） | 支持 | `FastshMcpProvider.create()` 返回 `StdioMcpClient`；2026-12-17 `FastshMcpProviderTest` 4/4（含真实握手 + 三工具真实调用，0 skipped） |
| 其余 21 个 MCP 提供商（npm 包 + 编辑器 mcpServers 写入） | 支持 | `AbstractExternalMcpInstallerProvider` 子类：`install/uninstall` 真实改写编辑器配置；`create()` 回占位客户端，工具执行需外部 MCP 服务（设计口径，非缺陷） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.ai.chat.pricing.ModelPricingProvider | datasearch | com.chua.common.support.datasearch.pricing.spi.DataSearchModelPricingProvider | utils-support-datasearch-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.pricing.ModelPricingProvider 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.ip.pool.ProxyFetcher | databay | com.chua.common.support.datasearch.network.proxy.DatabayFetcher | utils-support-datasearch-starter | 支持 | META-INF/extensions/com.chua.common.support.network.ip.pool.ProxyFetcher 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.ip.pool.ProxyFetcher | free-proxy-list | com.chua.common.support.datasearch.network.proxy.FreeProxyListFetcher | utils-support-datasearch-starter | 支持 | META-INF/extensions/com.chua.common.support.network.ip.pool.ProxyFetcher 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.ip.pool.ProxyFetcher | getfreeproxy | com.chua.common.support.datasearch.network.proxy.GetFreeProxyFetcher | utils-support-datasearch-starter | 支持 | META-INF/extensions/com.chua.common.support.network.ip.pool.ProxyFetcher 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.ip.pool.ProxyFetcher | monosans | com.chua.common.support.datasearch.network.proxy.MonosansProxyFetcher | utils-support-datasearch-starter | 支持 | META-INF/extensions/com.chua.common.support.network.ip.pool.ProxyFetcher 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.ip.pool.ProxyFetcher | netvortex | com.chua.common.support.datasearch.network.proxy.NetVortexFetcher | utils-support-datasearch-starter | 支持 | META-INF/extensions/com.chua.common.support.network.ip.pool.ProxyFetcher 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.ip.pool.ProxyFetcher | openproxylist | com.chua.common.support.datasearch.network.proxy.OpenProxyListFetcher | utils-support-datasearch-starter | 支持 | META-INF/extensions/com.chua.common.support.network.ip.pool.ProxyFetcher 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.ip.pool.ProxyFetcher | proxifly | com.chua.common.support.datasearch.network.proxy.ProxiflyProxyFetcher | utils-support-datasearch-starter | 支持 | META-INF/extensions/com.chua.common.support.network.ip.pool.ProxyFetcher 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.ip.pool.ProxyFetcher | proxy-scrape | com.chua.common.support.datasearch.network.proxy.ProxyScrapeFetcher | utils-support-datasearch-starter | 支持 | META-INF/extensions/com.chua.common.support.network.ip.pool.ProxyFetcher 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.ip.pool.ProxyFetcher | scdn | com.chua.common.support.datasearch.network.proxy.ScdnProxyFetcher | utils-support-datasearch-starter | 支持 | META-INF/extensions/com.chua.common.support.network.ip.pool.ProxyFetcher 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.ip.pool.ProxyFetcher | thespeedx | com.chua.common.support.datasearch.network.proxy.TheSpeedXProxyFetcher | utils-support-datasearch-starter | 支持 | META-INF/extensions/com.chua.common.support.network.ip.pool.ProxyFetcher 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.server.filter.ServerFilter | datasearch | com.chua.common.support.datasearch.server.filter.DataSearchServerFilter | utils-support-datasearch-starter | 支持 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.mcp.McpProvider | agent-browser | com.chua.common.support.datasearch.agent.AgentBrowserMcpProvider | utils-support-datasearch-starter | 支持 | META-INF/services/com.chua.common.support.ai.mcp.McpProvider 索引登记；`@Spi("agent-browser")` |
| com.chua.common.support.ai.mcp.McpProvider | brave-search | com.chua.common.support.datasearch.agent.BraveSearchMcpProvider | utils-support-datasearch-starter | 支持 | 同上索引；`@Spi("brave-search")`，需 Brave API Key |
| com.chua.common.support.ai.mcp.McpProvider | chrome-devtools | com.chua.common.support.datasearch.agent.ChromeDevToolsMcpProvider | utils-support-datasearch-starter | 支持 | 同上索引；`@Spi("chrome-devtools")` |
| com.chua.common.support.ai.mcp.McpProvider | context7 | com.chua.common.support.datasearch.agent.Context7McpProvider | utils-support-datasearch-starter | 支持 | 同上索引；`@Spi("context7")` |
| com.chua.common.support.ai.mcp.McpProvider | datasearch | com.chua.common.support.datasearch.agent.AgentEditorMcpProvider | utils-support-datasearch-starter | 支持 | 同上索引；`@Spi("datasearch")`，编辑器 MCP 配置入口 |
| com.chua.common.support.ai.mcp.McpProvider | fetch | com.chua.common.support.datasearch.agent.FetchMcpProvider | utils-support-datasearch-starter | 支持 | 同上索引；`@Spi("fetch")` |
| com.chua.common.support.ai.mcp.McpProvider | firecrawl | com.chua.common.support.datasearch.agent.FirecrawlMcpProvider | utils-support-datasearch-starter | 支持 | 同上索引；`@Spi("firecrawl")` |
| com.chua.common.support.ai.mcp.McpProvider | filesystem | com.chua.common.support.datasearch.agent.FilesystemMcpProvider | utils-support-datasearch-starter | 支持 | 同上索引；`@Spi("filesystem")` |
| com.chua.common.support.ai.mcp.McpProvider | git | com.chua.common.support.datasearch.agent.GitMcpProvider | utils-support-datasearch-starter | 支持 | 同上索引；`@Spi("git")` |
| com.chua.common.support.ai.mcp.McpProvider | github | com.chua.common.support.datasearch.skill.impl.GithubMcpProvider | utils-support-datasearch-starter | 支持 | 同上索引；`@Spi("github")` |
| com.chua.common.support.ai.mcp.McpProvider | memory | com.chua.common.support.datasearch.agent.MemoryMcpProvider | utils-support-datasearch-starter | 支持 | 同上索引；`@Spi("memory")` |
| com.chua.common.support.ai.mcp.McpProvider | notion | com.chua.common.support.datasearch.agent.NotionMcpProvider | utils-support-datasearch-starter | 支持 | 同上索引；`@Spi("notion")` |
| com.chua.common.support.ai.mcp.McpProvider | package-manager | com.chua.common.support.datasearch.software.spi.impl.PackageManagerMcpProvider | utils-support-datasearch-starter | 支持 | 同上索引；`@Spi("package-manager")` |
| com.chua.common.support.ai.mcp.McpProvider | playwright | com.chua.common.support.datasearch.agent.PlaywrightMcpProvider | utils-support-datasearch-starter | 支持 | 同上索引；`@Spi("playwright")` |
| com.chua.common.support.ai.mcp.McpProvider | puppeteer | com.chua.common.support.datasearch.agent.PuppeteerMcpProvider | utils-support-datasearch-starter | 支持 | 同上索引；`@Spi("puppeteer")` |
| com.chua.common.support.ai.mcp.McpProvider | sequential-thinking | com.chua.common.support.datasearch.agent.SequentialThinkingMcpProvider | utils-support-datasearch-starter | 支持 | 同上索引；`@Spi("sequential-thinking")` |
| com.chua.common.support.ai.mcp.McpProvider | skills-sh | com.chua.common.support.datasearch.skill.impl.SkillShMcpProvider | utils-support-datasearch-starter | 支持 | 同上索引；`@Spi("skills-sh")` |
| com.chua.common.support.ai.mcp.McpProvider | skillsmp | com.chua.common.support.datasearch.skill.impl.SkillsmpMcpProvider | utils-support-datasearch-starter | 支持 | 同上索引；`@Spi("skillsmp")` |
| com.chua.common.support.ai.mcp.McpProvider | slack | com.chua.common.support.datasearch.agent.SlackMcpProvider | utils-support-datasearch-starter | 支持 | 同上索引；`@Spi("slack")` |
| com.chua.common.support.ai.mcp.McpProvider | sqlite | com.chua.common.support.datasearch.agent.SqliteMcpProvider | utils-support-datasearch-starter | 支持 | 同上索引；`@Spi("sqlite")` |
| com.chua.common.support.ai.mcp.McpProvider | time | com.chua.common.support.datasearch.agent.TimeMcpProvider | utils-support-datasearch-starter | 支持 | 同上索引；`@Spi("time")` |
| com.chua.common.support.ai.mcp.McpProvider | fastsh | com.chua.common.support.datasearch.agent.FastshMcpProvider | utils-support-datasearch-starter | 支持 | 同上索引；`@Spi("fastsh")`，`create()` 返回 common 的 `StdioMcpClient` 拉起本机 `fastsh.exe mcp`（真实工具 `run`/`run_batch`/`session`）；2026-12-17 `FastshMcpProviderTest` 4/4 真实链路通过 |
| com.chua.common.support.ai.chat.pricing.ModelPricingProvider | - | -（消费） | utils-support-datasearch-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter/src/main/java/com/chua/common/support/datasearch/usage/spi/UsageFieldCompleter.java |
| com.chua.common.support.datasearch.emoji.spi.EmojiProvider | - | -（消费） | utils-support-datasearch-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter/src/main/java/com/chua/common/support/datasearch/server/filter/DataSearchServerFilter.java |
| com.chua.common.support.datasearch.music.spi.MusicSourceProvider | - | -（消费） | utils-support-datasearch-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter/src/main/java/com/chua/common/support/datasearch/agent/AgentEditorProvider.java、utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter/src/main/java/com/chua/common/support/datasearch/agent/AgentEditorProvider.java |
| com.chua.common.support.datasearch.pricing.spi.ModelMetricsProvider | - | -（消费） | utils-support-datasearch-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter/src/main/java/com/chua/common/support/datasearch/pricing/PricingSyncer.java、utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter/src/main/java/com/chua/common/support/datasearch/pricing/PricingSyncer.java |
| com.chua.common.support.datasearch.sms.spi.SmsCodeProvider | - | -（消费） | utils-support-datasearch-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter/src/main/java/com/chua/common/support/datasearch/sms/spi/impl/FreePhoneNumSmsCodeProvider.java |
| com.chua.common.support.datasearch.video.spi.ResourceProvider | - | -（消费） | utils-support-datasearch-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter/src/main/java/com/chua/common/support/datasearch/agent/AgentEditorProvider.java、utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter/src/main/java/com/chua/common/support/datasearch/agent/AgentEditorProvider.java |
| EmojiProvider | - | -（消费） | utils-support-datasearch-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter/src/main/java/com/chua/common/support/datasearch/emoji/spi/EmojiProvider.java |
| ModelMetricsProvider | - | -（消费） | utils-support-datasearch-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter/src/main/java/com/chua/common/support/datasearch/pricing/spi/DataSearchModelPricingProvider.java |
| ProxyFetcher | - | -（消费） | utils-support-datasearch-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter/src/main/java/com/chua/common/support/datasearch/network/proxy/ProxyFetcherFlow.java |
| ResourceProvider | - | -（消费） | utils-support-datasearch-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter/src/main/java/com/chua/common/support/datasearch/video/spi/VideoSearchService.java |
| VipParser | - | -（消费） | utils-support-datasearch-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter/src/main/java/com/chua/common/support/datasearch/video/spi/VipParseService.java |

## 4. 任务：已完成

- ~~天气/用量/VIP 门户测试按业务结论重构~~（2026-12-24，证据：`WeatherProviderTest` 删除 15 个私有解析反射用例，仅保留 `WeatherProvider` 公开入口的空参拒绝与统一天气实体不可变契约；`UsageParserTest` 2/2 通过 `UsageParser.streamAll()` + 临时 JSONL 回读标准 `AiUsage`；`VipParserTest` 8/8 通过 `VipParseService` + 本机 `HttpServer` 回读 direct/JSON 播放地址、错误语义与无网络副作用；合计 13/13，Failures 0，Errors 0，Skipped 0）
- ~~Subtitle/Music/SMS/Region 测试按公开门户重构~~（2026-12-24，证据：`SubtitleSearchProviderTest` 1/1（空关键词业务拒绝）；`MusicSourceProviderTest` 2/2（网易云/QQ 音乐公开来源和详情契约，删除私有节点映射反射）；`SmsCodeProviderTest` 1/1（公开入口无号码时空结果、无伪造短信）；`RegionProviderTest` 删除（全部用例为私有 parse/mapLevel/cache 字段反射，公开接口无可注入外部端点，无法形成业务闭环）；本批运行合计 4/4，Failures 0，Errors 0，Skipped 0）
- ~~弱断言测试清理（datasearch 五个测试类）~~（2026-12-24，证据：`PluginOnlineProviderTest` 6/6、`ModelMetricsProviderTest` 8/8、`SkillOfflineProviderTest` 6/6、`SmsCodeProviderTest` 6/6、`ResourceProviderTest` 11/11，合计 37/37，0 skipped；删除纯 SPI 注册/内部状态/资源存在性断言，`getPlugins`/`getMetrics`/`searchResource` 改为真实结果或错误语义断言）
- ~~八文件限定效率与默认 Locale 语义复核：LmStudioUsageParser~~（2026-12-22，证据：全文 1–411 行五维审阅；保留 LOG_TIME_FORMAT 缓存，1 个解析点读取当前 FORMAT Locale，默认时区与 mtime 兜底不变；模块离线 `compile -DskipTests -Dmaven.test.skip=true` BUILD SUCCESS、真实 EXIT=0；核心 Java 双 Locale 对照 30 项通过、EXIT=0；源码及文档 BOM/NOT_UTF8/FFFD=0。未测真实日志目录链路与性能 A/B。）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~MCP 提供商组补进 §2/§3 并做真实链路验证（`fastsh` 等 22 个 `McpProvider` 实现）~~（2026-12-17，证据：`mvn -o test -Dtest=FastshMcpProviderTest,McpProviderTest` → Tests run: 11, Failures: 0, Errors: 0, Skipped: 0（含真实 `fastsh.exe mcp` 握手与 `run`/`run_batch`/`session` 调用）；`mvn -o -q compile` EXIT=0；README「技能、插件与 MCP 编辑器配置」已含 fastsh 解析口径；`docs/capability-matrix.md` 已补 FastshMcpProvider 与 22 实现计数）
- ~~依赖瘦身：spring-boot-autoconfigure optional→provided~~（2026-12-14，证据：DatabaseUsageParser 源码直接引用 @Component/@ConditionalOnProperty/ObjectProvider，转 provided 不传递；`mvn -o -llr clean compile` EXIT=0）

## 5. 任务：进行中

- 三仓全生产源码逐文件效率复核（2026-12-22）：usage parser 改为迭代读取、MacCMS 日期格式器提至类级；下一步完成文件台账与编码/模块编译证据，未做性能 A/B。

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：DatabayFetcher、DataSearchModelPricingProvider、FreeProxyListFetcher、GetFreeProxyFetcher、MonosansProxyFetcher、NetVortexFetcher；MCP 侧 `AbstractExternalMcpInstallerProvider`（21 个外部安装器基类）与 `FastshMcpProvider`（唯一真实 stdio 执行者，客户端为 common 的 `StdioMcpClient`）
- 当前有效口径：SPI 口径：ServiceProvider + 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；`McpProvider` 现有 22 个实现仍在**历史** `META-INF/services` 索引里（`McpProviderTest` 锁定数量，`ServiceProvider` 会同时读两类索引），**新增实现按 2026-12-17 规则写 `META-INF/extensions/<接口FQN>` 且必须标 `@Spi`**，不要再新增 services 文件——只写索引不标 `@Spi` 的实现会被静默丢弃；fastsh 支持 = SPI 名 `fastsh`，`create()` 拉起本机 `fastsh.exe mcp`（可执行文件解析顺序：系统属性 `fastsh.exe` > 环境变量 `FASTSH_EXE` > `%LOCALAPPDATA%\fastsh\fastsh.exe` > PATH），可选根目录围栏 `fastsh.root`/`FASTSH_ROOT` 拼成 `mcp [--root <目录>]`，超时经 `fastsh.startup-timeout-ms`/`fastsh.request-timeout-ms` 覆盖；直接依赖 3 个内部模块
- 易踩坑：① 其余 21 个 `McpProvider` 的 `create()` 是占位客户端，只负责工具清单与「写入编辑器 mcpServers」，工具执行必须由外部 MCP 服务承担——不要按「拿到 McpClient 就能调工具」判成缺陷；② `fastsh` 真实链路测试依赖本机安装，未装时 `assumeTrue` 计 skipped（本机已装，实测 0 skipped）；③ fastsh 是 Windows 原生 exe，`fastsh` 相对名必须能被 PATH/PATHEXT 解析，否则 `StdioMcpClient.init()` 抛「拉起 MCP 服务进程失败」而不是静默超时；④ 改 MCP 提供商数量时必须同步 `McpProviderTest.EXPECTED_COUNT` 与 README / 能力矩阵计数
- 最近一次大任务结论：2026-12-24 弱断言测试清理完成（datasearch 五测试类 37/37 全过：PluginOnlineProviderTest 6、ModelMetricsProviderTest 8、SkillOfflineProviderTest 6、SmsCodeProviderTest 6、ResourceProviderTest 11），删除了纯 SPI 注册/内部状态断言并改写为真实结果断言。2026-12-17 补齐 MCP 提供商文档并验证 fastsh 真实链路（`FastshMcpProviderTest` 4/4：真握手 + `run`/`run_batch`/`session`；`McpProviderTest` 7/7；模块 compile EXIT=0）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
