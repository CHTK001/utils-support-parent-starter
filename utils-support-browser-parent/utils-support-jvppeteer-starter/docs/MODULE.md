模块：utils-support-jvppeteer-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-browser-parent/utils-support-jvppeteer-starter｜构建：pom.xml｜最后更新：2026-12-16

## 1. 模块说明

- 一句话定位：Jvppeteer 浏览器自动化：JS 渲染抓取 + 页面截图 + 浏览器反代对话客户端，与 playwright-starter 对等（utils-support-jvppeteer-starter，utils-support-parent-starter/utils-support-network-parent/utils-support-jvppeteer-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 4 个接口、6 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.ai.chat.ChatClient、com.chua.common.support.browser.BrowserEngine、com.chua.crawler.support.SpiderFetcher、com.chua.crawler.support.SpiderParser；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.ai.chat.ChatClient（2 个实现） | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.browser.BrowserEngine（2 个实现） | 支持 | META-INF/extensions/com.chua.common.support.browser.BrowserEngine 索引（实现明细见 §3） |
| SPI 实现组 com.chua.crawler.support.SpiderFetcher（1 个实现） | 支持 | META-INF/extensions/com.chua.crawler.support.SpiderFetcher 索引（实现明细见 §3） |
| SPI 实现组 com.chua.crawler.support.SpiderParser（1 个实现） | 支持 | META-INF/extensions/com.chua.crawler.support.SpiderParser 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.ai.chat.ChatClient | jvppeteer-doubao-proxy | com.chua.common.support.browser.chat.DoubaoProxyChatClient | utils-support-jvppeteer-starter | 未实测 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引登记；本模块未找到实现类文件 |
| com.chua.common.support.ai.chat.ChatClient | jvppeteer-qwen-proxy | com.chua.common.support.browser.chat.QwenProxyChatClient | utils-support-jvppeteer-starter | 未实测 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引登记；本模块未找到实现类文件 |
| com.chua.common.support.browser.BrowserEngine | pupper | com.chua.jvppeteer.support.browser.PupperBrowserEngine | utils-support-jvppeteer-starter | 支持 | META-INF/extensions/com.chua.common.support.browser.BrowserEngine 索引登记；本模块源码含实现类 |
| com.chua.common.support.browser.BrowserEngine | jvppeteer | com.chua.jvppeteer.support.browser.PupperBrowserEngine | utils-support-jvppeteer-starter | 支持 | META-INF/extensions/com.chua.common.support.browser.BrowserEngine 索引登记；本模块源码含实现类 |
| com.chua.crawler.support.SpiderFetcher | jvppeteer | com.chua.jvppeteer.support.spider.JvppeteerFetcher | utils-support-jvppeteer-starter | 支持 | META-INF/extensions/com.chua.crawler.support.SpiderFetcher 索引登记；本模块源码含实现类 |
| com.chua.crawler.support.SpiderParser | jvppeteer | com.chua.jvppeteer.support.spider.JvppeteerParser | utils-support-jvppeteer-starter | 支持 | META-INF/extensions/com.chua.crawler.support.SpiderParser 索引登记；本模块源码含实现类 |

## 4. 任务：已完成

- ~~按 2026-12-24 JUnit 功能结论红线清理弱用例~~（2026-12-24，证据：删除 `enginesAreDiscoverableByName`（仅 SPI 非空查询）与 `pageAdapterImplementsEveryContractMethod`（纯静态反射契约）；`BrowserEnginePortalTest` 改写为经 `BrowserEngine.of` 关闭引擎后 `openPage` 显式抛 `IllegalStateException` 且消息含「已关闭」（覆盖 `jvppeteer`/`pupper` 双别名）；`mvn -o -f utils-support-parent-starter/pom.xml -pl utils-support-browser-parent/utils-support-jvppeteer-starter test -Dtest=BrowserEnginePortalTest -Dmaven.test.skip=false -DskipTests=false`：Tests run: 1, Failures: 0, Errors: 0, Skipped: 0，与 `@Test` 1 一致）
- ~~全仓 `Class.forName` 收口到 `ReflectUtils`~~（2026-12-17，证据：`BrowserEnginePortalTest` 1 处改为 `ReflectUtils.loadClass(...)`（解析嵌套适配器类），保留 `ClassNotFoundException` 语义；`mvn -o -q test-compile -Dmaven.test.skip=false` EXIT=0；BOM=0/严格 UTF-8/U+FFFD=0）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：DoubaoProxyChatClient、JvppeteerFetcher、JvppeteerParser、PupperBrowserEngine、QwenProxyChatClient
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 2 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
