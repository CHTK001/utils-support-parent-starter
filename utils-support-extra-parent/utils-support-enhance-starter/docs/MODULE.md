模块：utils-support-enhance-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-extra-parent/utils-support-enhance-starter｜构建：pom.xml｜最后更新：2026-12-21

## 1. 模块说明

- 一句话定位：增强工具模块：emoji、HTTP Server 安全过滤器、按天备份策略、Linux.do 只读客户端与主题目录轮询（utils-support-enhance-starter，utils-support-parent-starter/utils-support-extra-parent/utils-support-enhance-starter）
- 依赖方向：上游（本模块直接依赖 `utils-support-common-starter`，不依赖 Spring/业务 starter）；下游（被需要增强能力的宿主或独立使用方按需引入）
- 边界：归属本模块的业务：emoji 工具、`ServerFilter` 安全/治理实现、`BackupStrategy` daily 策略、Linux.do 客户端（`com.chua.enhance.support.linuxdo`）与 `PolledDirectory` 的 `linuxdo` 实现；不归属本模块：HTTP 服务端/请求响应模型、Linux.do 写操作（发帖/回复/点赞）、Cloudflare 挑战求解（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 3 个接口、13 条实现登记；`LinuxDoClient.create(setting)` 为非 SPI 客户端入口
- 协作契约：提供 SPI：com.chua.common.support.network.server.filter.ServerFilter、com.chua.common.support.task.backup.BackupStrategy、com.chua.common.support.lang.directory.PolledDirectory；消费 SPI：无（ServiceProvider.of 用于测试与目录消费方，模块内不依赖外部 SPI）
- 协作契约（与相邻模块）：`PolledDirectory` 的 `linuxdo` 实现按 `getNewExtension("linuxdo", listenPath, environment)` 实例化，从 `DirectoryPollerEnvironment` 的 `linuxdo.*`（兼容裸键）读取数据源与鉴权配置

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.network.server.filter.ServerFilter（11 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.task.backup.BackupStrategy（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.task.backup.BackupStrategy 索引（本模块 `@Spi("daily")` 的 EnhanceBackupStrategyProvider） |
| Linux.do 只读客户端（主题列表/主题详情/帖子/分类/标签/搜索/用户/当前用户/通知/最新帖子流） | 支持 | `com.chua.enhance.support.linuxdo.LinuxDoClient`；`LinuxDoClientTest` 5/5 本地 HTTP 门户测试（请求头、查询参数、响应模型、Cloudflare/HTTP 错误语义） |
| Linux.do 主题目录轮询（PolledDirectory SPI `linuxdo`） | 支持 | `com.chua.enhance.support.linuxdo.directory.LinuxDoPolledDirectory` + `META-INF/extensions/com.chua.common.support.lang.directory.PolledDirectory`；`LinuxDoPolledDirectoryTest` 4/4（基线、CREATE/MODIFY/DELETE、基线失败静默建基、SPI 实例化、category 数据源） |
| Linux.do 线上真实链路（Cloudflare 后站点实连） | 支持 | 真实 API 实测（LiveProbe，经本地代理 + 浏览器获取的 `cf_clearance` Cookie）：`latest` 30 个主题、主题详情 20 楼/747 楼流、`categories` 12 个分类、`tags` 2301 个标签且 `count` 映射正确；`top_tags` / `tags` 实测为对象数组（单主题可为单对象），已用 `LinuxDoTagListDeserializer` 兼容 |
| Linux.do 需登录态接口（new/unread/unseen/posted/notifications/currentUser/search） | 未实测 | 需真实登录 Cookie 或 User-Api-Key；当前只验证了匿名可读接口，响应模型已按同一套 Discourse 契约实现 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.network.server.filter.ServerFilter | auth | com.chua.enhance.support.network.server.filter.security.AuthServerFilter | utils-support-enhance-starter | 支持 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.server.filter.ServerFilter | cors-header | com.chua.enhance.support.network.server.filter.security.CorsServerFilter | utils-support-enhance-starter | 支持 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.server.filter.ServerFilter | crawler | com.chua.enhance.support.network.server.filter.security.CrawlerServerFilter | utils-support-enhance-starter | 支持 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.server.filter.ServerFilter | dos | com.chua.enhance.support.network.server.filter.security.DosServerFilter | utils-support-enhance-starter | 支持 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.server.filter.ServerFilter | ip-rate-limit | com.chua.enhance.support.network.server.filter.security.IpRateLimitServerFilter | utils-support-enhance-starter | 支持 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.server.filter.ServerFilter | request-log | com.chua.enhance.support.network.server.filter.security.LoggingServerFilter | utils-support-enhance-starter | 支持 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.server.filter.ServerFilter | path-traversal | com.chua.enhance.support.network.server.filter.security.PathTraversalServerFilter | utils-support-enhance-starter | 支持 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.server.filter.ServerFilter | qps-limit | com.chua.enhance.support.network.server.filter.security.QpsServerFilter | utils-support-enhance-starter | 支持 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.server.filter.ServerFilter | signature | com.chua.enhance.support.network.server.filter.security.SignatureServerFilter | utils-support-enhance-starter | 支持 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.server.filter.ServerFilter | ssrf | com.chua.enhance.support.network.server.filter.security.SsrfServerFilter | utils-support-enhance-starter | 支持 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.server.filter.ServerFilter | xss | com.chua.enhance.support.network.server.filter.security.XssServerFilter | utils-support-enhance-starter | 支持 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.task.backup.BackupStrategy | daily | com.chua.enhance.support.backup.EnhanceBackupStrategyProvider | utils-support-enhance-starter | 支持 | META-INF/extensions/com.chua.common.support.task.backup.BackupStrategy 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.directory.PolledDirectory | linuxdo | com.chua.enhance.support.linuxdo.directory.LinuxDoPolledDirectory | utils-support-enhance-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.directory.PolledDirectory 索引登记 + 类上 `@Spi("linuxdo")`；LinuxDoPolledDirectoryTest SPI 用例通过 |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~Linux.do 只读客户端与 PolledDirectory（linuxdo）实现~~（2026-12-21，证据：`mvn -o -q compile -DskipTests` EXIT=0；`mvn -o test -Dmaven.test.skip=false -DskipTests=false` Tests run 9 / Failures 0 / Errors 0 / Skipped 0；BOM=0 / UTF-8 校验通过 / U+FFFD=0；真实 API LiveProbe 通过：latest topics=30 / topic posts=20 stream=747 / categories=12 / tags=2301）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- Linux.do 需登录态接口（new/unread/unseen/posted/notifications/currentUser/search）真实验收：需提供真实登录 Cookie 或 User-Api-Key；匿名可读接口与本模块全部离线门户测试已通过，线上实测发现并修复了 `top_tags`/`tags` 对象结构差异。

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`LinuxDoClient`（`create(setting)` / `create()`，只读 API）、`LinuxDoClientSetting`（builder，Cookie/User-Agent/User API Key/站点 API Key/代理/超时/额外头）、`LinuxDoException`（带 HTTP 状态码、响应体摘要、Cloudflare 挑战标记）、`LinuxDoPolledDirectory`（SPI `linuxdo`，`getNewExtension("linuxdo", listenPath, environment)`，也可直接构造或注入客户端）、`com.chua.enhance.support.linuxdo.model.*` 记录响应模型
- 当前有效口径：Linux.do 走 Discourse JSON 接口（`/latest.json`、`/top.json`、`/hot.json`、`/new.json`、`/unread.json`、`/unseen.json`、`/posted.json`、`/c/{slug}/{id}.json`、`/t/{id}.json`、`/posts/{id}.json`、`/posts.json`、`/categories.json`、`/tags.json`、`/u/{username}.json`、`/session/current.json`、`/notifications.json`、`/filter.json?q=...`、`/search.json`）；标签过滤统一走 `filter.json?q=tag:<标签>`（meta 上 `/tag/x.json` 为 404）；轮询数据源 `latest/top[:period]/hot/new/unread/unseen/posted/category/tag/filter/search`，键为 `linuxdo.*`（兼容裸键）
- 轮询语义：`start` 先取基线不派发；基线失败不阻断，首次成功 `upgrade` 静默建基；之后 CREATE（新主题 ID）/MODIFY（title、postsCount、replyCount、highestPostNumber、lastPostedAt、bumpedAt、categoryId、tags、closed、archived、pinned 变化）/DELETE（从列表消失）；`EventObserver.source` 为 `LinuxDoTopic`，`triggerFile` 为主题 ID；单轮失败不改快照，仅触发 `onError`
- 易踩坑：Linux.do 处于 Cloudflare 后，必须带与 Cookie 匹配的 User-Agent 与出口代理，否则 `403/429 cf-mitigated: challenge`；**真实响应 `top_tags` 是 `[{id,name,slug}]` 对象数组、主题 `tags` 可为对象数组或单对象**（不是 meta 站点的字符串数组），由 `LinuxDoTagListDeserializer` 统一归一为 `List<LinuxDoTag>`；`/tags.json` 计数键是 `count` 而非 `topic_count`（`@JsonAlias("count")` 兼容）；`User-Api-Key` 在 Linux.do 只读权限可用但写权限已被站点关闭，写操作不要实现；`views`/`likeCount` 属高频噪声，不参与 MODIFY 判定；`/filter.json` 页码从 0 开始而 `/search.json` 页码从 1 开始
- 最近一次大任务结论：2026-12-21 新增 Linux.do 客户端与 `linuxdo` PolledDirectory 实现到本模块；离线门户测试 9/9 通过（LinuxDoClientTest 5 + LinuxDoPolledDirectoryTest 4）；真实 API LiveProbe 实测通过（经本地代理 + 浏览器 `cf_clearance` Cookie：latest 30 主题、topic 20 楼/747 楼流、categories 12、tags 2301）；需登录态接口未实测（见 §6）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
