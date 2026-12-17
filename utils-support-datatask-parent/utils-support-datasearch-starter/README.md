# utils-support-datasearch-starter

数据源适配与检索实现集合：视频/音乐搜索、天气与地理信息等在线查询，AI 工具的本地用量和会话解析，技能/插件/MCP 目录，以及模型价格与能力目录。另有一个可选的 `ServerFilter`，把这些查询能力暴露为统一 REST 接口。它不负责宿主的数据落库、账号权限、任务调度或模型推理。

## 安装与依赖

JDK 25：

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-datasearch-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

当前依赖包含 common、datasource、SQLite、Playwright、Jsoup、Reactor、zstd-jni，以及仅用于 `DatabaseUsageParser` 容器注解的 `spring-boot-autoconfigure`（可选，不引入 spring-jdbc 或连接池）。核心调用通过公共门面或 `ServiceProvider` 查找 SPI；不是所有查询都需要浏览器。POM 的历史描述提到 WebDAV/JDBC/同步输入，实际文件存储、数据库和同步执行能力应分别查看对应模块。

SPI 实现同时存在两类索引：**推荐的 `META-INF/extensions`**（实现须标 `@Spi`，按名取用）与历史的 `META-INF/services`；两者都由 `ServiceProvider` 读取（**不是 JDK `ServiceLoader`**）。新增 SPI 一律写 `META-INF/extensions`，不要再新增 `META-INF/services`。取实现名不要只凭接口猜，按下面各节的名称或直接 `getExtensions()` 枚举。

## 视频与音乐

```java
import com.chua.common.support.datasearch.video.model.VideoSearch;
import com.chua.common.support.datasearch.video.spi.ResourceProvider;
import com.chua.common.support.datasearch.video.spi.VideoSearchService;
import com.chua.common.support.datasearch.music.spi.MusicSourceProvider;
import com.chua.common.support.spi.ServiceProvider;

// 先枚举当前可用的视频源 / 音乐源
System.out.println(ServiceProvider.of(ResourceProvider.class).getExtensions());
System.out.println(ServiceProvider.of(MusicSourceProvider.class).getExtensions());

// 单源检索：按 SPI 名选源，返回该源自己的分页结果
var search = new VideoSearch("纪录片");
search.setPage(1);
search.setPageSize(10);
ResourceProvider bilibili = ServiceProvider.of(ResourceProvider.class).getExtension("bilibili");
if (bilibili == null) {
    throw new IllegalStateException("bilibili 视频源未安装");
}
System.out.println(bilibili.searchResource(search).getData());

// 聚合检索：VideoSearchService 遍历全部 ResourceProvider（跳过封禁源），单源异常不影响整体
var videos = new VideoSearchService().search(search);
System.out.println(videos.getData());

var music = ServiceProvider.of(MusicSourceProvider.class).getExtension("netease");
if (music == null) {
    throw new IllegalStateException("音乐源未安装");
}
System.out.println(music.search("民乐", 1, 10));
```

`VideoSearchService` 不是另一套实现，而是对 `ResourceProvider` SPI 的聚合门面：依次查询已登记且未被 `VideoProviderRegistry` 封禁的源，单源异常跳过。结果合并各源当前页，total 为各源 total 之和；没有全局去重或再次分页，返回行数可能超过 pageSize。需要限定某个源时按 SPI 名取对应 `ResourceProvider`；新增视频源只需注册 SPI，聚合门面无需改动。

`ResourceProvider` 当前注册 21 个源：`bilibili`、`douban`、`douban2`、`duanjuw`、`ikantv`、`maccms`、`muou`、`quark`、`quarktv`、`wanou`、`wuji`、`btmulu`、`dmhy`、`nyaa`、`torrentkitty`、`apibay`、`mikan`、`limetorrents`、`zhongziso`、`rutor`、`html-magnet`（最后一个为可配置的通用磁力站模板）。字幕查询注册 `subhd`（`SubtitleSearchProvider`，实现类名为 `DemoSubtitleSearchProvider` 但走真实链路：优先 subhd.tv API，失效时降级 HTML 搜索页抓取）；`VipParser` 注册 `direct` 与 `json` 两个解析器，由 `VipParseService` 编排。解析依赖源实际返回的地址，不保证解除平台权限限制。音乐注册源为 `tx` 与 `netease`，接口包括歌曲/歌单搜索、分类、歌单详情与曲目详情；数据和播放地址受上游登录、地域、版权与接口变化影响。

### 可配置磁力站（`html-magnet`）

`html-magnet` 不绑定具体站点，搜索地址模板与 CSS 选择器全部来自配置，新增一个磁力站通常只需改配置。配置来源优先级：`VideoSource` 字段（编程注入）> 系统属性 > 环境变量（点号转下划线大写，如 `VIDEO_SEARCH_HTML_ITEM`）。

| `VideoSource` 字段 | 系统属性 | 说明 |
| --- | --- | --- |
| `videoSourceUrl` | `video.search.html.url` | 搜索地址模板，支持 `{kw}`、`{page}`、`{pageIndex}` |
| `videoSourceItemSelector` | `video.search.html.item` | 结果条目选择器（配置了地址时必填） |
| `videoSourceTitleSelector` | `video.search.html.title` | 条目内标题选择器 |
| `videoSourceMagnetSelector` | `video.search.html.magnet` | 磁力元素选择器，默认 `a[href^=magnet:]` |
| `videoSourceDetailSelector` | `video.search.html.detail` | 详情页链接选择器，列表页无磁力时二次抓取 |
| `videoSourceSizeSelector` | `video.search.html.size` | 条目内大小选择器 |
| `videoSourceDateSelector` | `video.search.html.date` | 条目内发布日期选择器 |

行为边界：未配置搜索地址时返回空页而不报错（避免污染聚合结果）；配置了地址但缺少条目选择器时返回错误提示；两级抓取时每次检索最多请求 5 个详情页，单页结果最多 100 条。

多站点用 `video.search.html.sites` 配 JSON 数组，结果合并后按 infohash 去重，单站点失败不影响其它站点：

```bash
-Dvideo.search.html.sites=[{"name":"nyaa","url":"https://nyaa.si/?f=0&c=0_0&q={kw}&p={page}","item":"table.torrent-list tbody tr","title":"td:nth-child(2) a:not(.comments)","size":"td:nth-child(4)","date":"td:nth-child(5)"}]
```

## 天气、定位与逆地理编码

```java
import com.chua.common.support.datasearch.weather.spi.WeatherProvider;
import com.chua.common.support.datasearch.geocode.spi.GeocodeProvider;
import com.chua.common.support.spi.ServiceProvider;

var weatherProvider = ServiceProvider.of(WeatherProvider.class).getExtension("open-meteo");
if (weatherProvider == null) {
    throw new IllegalStateException("天气数据源未安装");
}
var beijing = weatherProvider.getWeather("北京");
var byCoord = weatherProvider.getWeather(39.9042, 116.4074, 3);
System.out.println(beijing.weatherCode() + " / " + beijing.tempC());
System.out.println(byCoord.forecast().size());

var geocode = ServiceProvider.of(GeocodeProvider.class).getExtension("bigdatacloud");
if (geocode != null) {
    System.out.println(geocode.reverseGeocode(39.9042, 116.4074));
    System.out.println(geocode.ipToAddress("8.8.8.8"));
}
```

天气注册两个源：`open-meteo`（首选，支持城市名与经纬度，提供 WMO 4677 天气码、逐小时和逐日预报，进程内 LRU 缓存 32 条 / 30 分钟）与 `wttr-in`（只保证城市名查询，没有 WMO 码口径）。坐标查询返回 `null` 表示该源不支持或不可达，调用方应换源，不要当成「当地无数据」。`WeatherInfo` 是 record，`weatherCode` 是图标与文案的唯一依据，`weatherDesc` 只用于展示。

逆地理编码当前注册 `bigdatacloud`：`reverseGeocode` 把经纬度转地址，`ipToAddress` 先经 `LocationProvider` 定位再逆编码，定位失败时回退行政信息拼接。两个方法失败都返回空值而非抛异常。在线源的可用性、配额与响应格式由第三方决定，本模块没有离线兜底数据。

## 其它查询族

| 领域 | SPI | 已注册名称 | 配置与边界 |
| --- | --- | --- | --- |
| 天气 | `WeatherProvider` | `open-meteo`、`wttr-in` | 城市名或坐标；只有 `open-meteo` 提供 WMO 码与预报 |
| 定位 / 逆地理 / 区划 | `LocationProvider`、`GeocodeProvider`、`RegionProvider` | `ip-api`、`bigdatacloud`、`alibaba` | 在线查询，失败返回空值；无离线兜底 |
| 节假日 / 汉字 / 成语 / 诗词 | `HolidayProvider`、`HanziProvider`、`IdiomProvider`、`PoetryProvider` | `online`、`chinese-xinhua`、`chinese-xinhua`、`chinese-poetry` | 数据来自公开在线源；字段口径由各 Provider 定义 |
| 手机归属地 / 星座 | `PhoneLocationProvider`、`HoroscopeProvider` | `tenapi`、`vvhan` | 在线查询；号段与星座文案随上游变化 |
| 汇率 / 台风 | `ExchangeRateProvider`、`TyphoonProvider` | `open-exchange-rate`、`zhejiang-typhoon` | 汇率与台风数据实时性由上游决定 |
| 快递 | `ExpressProvider` | **无注册实现** | 接口与模型已定义，但 `META-INF/services/...ExpressProvider` 为空且源码无实现类；`/datasearch/express` 返回 404 `express provider not found`，不能当作已有可用查询平台 |
| 临时邮箱 | `EmailProvider` | `mail-tm`、`mailnest`、`luckmail`、`fce` | 邮箱地址与邮件来自第三方；四个实现都带 `@Spi`，`fce` 另在 `META-INF/services` 登记 |
| 短信接码 | `SmsCodeProvider` | `jiemahao`、`freephonenum` | 号码与短信来自第三方；接码读取使用 Playwright，受站点挑战限制 |
| 表情 | `EmojiProvider` | `doutula`、`bing`、`memecub` | 在线图片检索，返回的是外链而非本地素材；`memecub` 需密钥（见下节） |
| 代理列表 | `ProxyFetcher` | `databay`、`free-proxy-list`、`getfreeproxy`、`netvortex`、`proxy-scrape` | 只抓取公开列表；条目存在不证明代理可达 |
| 软件包信息 | `SoftwareProvider` | `npm`、`pip`、`cargo`、`gem`、`composer`、`nuget`、`go`、`conda`、`helm`、`vcpkg`、`pacman`、`package-manager` | 查询包元数据；不负责安装或版本解析 |

> 上表名称来自源码 `@Spi` 声明与 SPI 索引（`META-INF/extensions` 优先，历史 `META-INF/services` 仍被读取）；`ServiceProvider.of(...).getExtensions()` 返回大写名称，按名称取实现时大小写不敏感。

各 SPI 注册名及实现见本模块 `src/main/resources/META-INF/extensions`（推荐口径）与历史 `META-INF/services`。在线接口需要真实网络与可能的 API Key/Cookie；本地解析需要相应文件及读取权限。Playwright 路径还需要浏览器和可用会话。当前模块没有统一的“零配置即可全部使用”保证。

### 表情包：memecub

`memecub` 走官方 `GET https://memecub.com/api/v1/search`，返回原图地址（`url`）、详情页（`page_url`）、
授权代码（`license.code`）与署名行（`attribution`）；后两者在 `EmojiInfo.tags` 里透出（可商用时追加 `可商用`）。

```java
import com.chua.common.support.datasearch.emoji.spi.EmojiProvider;
import com.chua.common.support.spi.ServiceProvider;

EmojiProvider memecub = ServiceProvider.of(EmojiProvider.class).getExtension("memecub");
if (memecub != null) {
    System.out.println(memecub.search("无语", 1));
}
```

- **密钥**：系统属性 `-Dmemecub.api.key=<key>` 优先，其次环境变量 `MEMECUB_API_KEY`。未配置也能调用，但只吃免费体验额度（每 IP 每日 20 次）。
- **计费**：配置密钥后每次检索扣 1 额度（免费账号每月 1000 额度）；实现内按「关键词 + 页码」缓存结果，命中缓存不再请求。`HTTP 402` 是额度不足，`HTTP 429` 是限流或免费额度用完，两种情况都只返回空列表，不重试。
- **分页**：`page` 映射到接口的 `offset`（每页 20 条，上限 50）；`page < 1` 按第 1 页处理。
- **不参与本地离线兜底**：该源完全依赖外网与额度，未配置密钥且当日额度耗尽时整源返回空，不影响 `doutula` / `bing`。
- **勿把返回的外链当本站素材**：图片托管在上游 CDN，版权与商用许可以 `tags` 中的授权代码和署名为准。


## 内置 REST 接口

`DataSearchServerFilter` 实现 `ServerFilter`，把上述查询暴露在 `/datasearch/**`，响应统一为 `{"code":200,"msg":"ok","data":...}`；实现不存在时返回 `code=404`，缺少必填参数返回 `code=400`。它只在被加入宿主的 `Server` 过滤链后生效，引入依赖不会自动启动服务。

| 方法 | 路径与参数 |
| --- | --- |
| GET | `/datasearch` 或 `/datasearch/`：接口索引 |
| GET | `/datasearch/page`、`/datasearch/ui`：内置查询页 |
| GET | `/datasearch/idiom/get?word=`、`/idiom/search?keyword=&limit=`、`/idiom/chain?word=&limit=`、`/idiom/first-char?char=&limit=`、`/idiom/random` |
| GET | `/datasearch/poetry/random`、`/poetry/author?author=&limit=`、`/poetry/search?keyword=&limit=` |
| GET | `/datasearch/hanzi/get?character=`、`/hanzi/search?keyword=&limit=`、`/hanzi/random` |
| GET | `/datasearch/phone?phone=`、`/horoscope?sign=&type=`、`/weather?city=`、`/express?trackingNo=` |
| GET | `/datasearch/holiday/check?date=yyyy-MM-dd`、`/holiday/list?year=` |
| GET | `/datasearch/region?level=`、`/region/children?parent=`、`/region/tree?level=` |
| GET | `/datasearch/exchange/rate?from=&to=`、`/exchange/rates?base=` |
| GET | `/datasearch/typhoon/active`、`/typhoon/detail?tfid=` |
| GET | `/datasearch/location/self`、`/location/ip?ip=`、`/geocode/reverse?lat=&lon=`、`/geocode/ip?ip=` |
| GET | `/datasearch/emoji/search?keyword=&page=&source=`、`/emoji/sources` |

`/emoji/search` 未指定 `source` 时聚合全部已注册表情源并按原图地址去重。`memecub` 是付费/限额源，
需要额度时按 `source=memecub` 单独调用，避免与 `doutula` / `bing` 一起聚合时每次多扣 1 额度。

`limit` 缺省或非法时为 `0`，具体含义由各 Provider 决定（通常表示不限制或使用默认值）。`region` 的 `level` 缺省为 2，非数字也回落到 2。过滤器排序为 `Integer.MAX_VALUE - 50`，只处理 HTTP 协议；挂载前应确认没有其它过滤器占用 `/datasearch` 前缀。

`/datasearch/express` 走 `loadFirst(ExpressProvider.class)`：当前没有注册实现，因此固定返回 404 `express provider not found`；宿主自行实现并注册 `ExpressProvider` 后该路由才可用。

```java
import com.chua.common.support.datasearch.server.filter.DataSearchServerFilter;

// 以宿主实际的 Server 类型为准，这里只表达「加入过滤链」
server.addFilter(new DataSearchServerFilter());
```

以上是过滤器契约用法；本 README 未启动服务器，也未调用任何在线路由。

## AI 工具的本地用量

```java
import com.chua.common.support.datasearch.usage.spi.UsageParser;
import com.chua.common.support.spi.ServiceProvider;
import java.time.Duration;

// 枚举当前 classpath 下的用量解析器；包含 scnet、opencode、claude-code 等
System.out.println(ServiceProvider.of(UsageParser.class).getExtensions());

// 不传参数时读取当前用户主目录；这里仅消费前 100 条，避免全量收集。
UsageParser parser = ServiceProvider.of(UsageParser.class).getExtension("scnet");
if (parser == null) {
    throw new IllegalStateException("SCNet 用量解析器未安装");
}
var sample = parser.streamAll().take(100).collectList().block(Duration.ofSeconds(30));
System.out.println(sample);
```

`UsageParser` 是 SPI：`getExtensions()` 枚举解析器名，`getExtension(name)` 取实例，`getNewExtension(name, args...)` 可把自定义根目录传给构造器。新增工具格式只需实现接口并注册，不需要修改调用方。

`UsageParser.streamAll()` 返回 `Flux<AiUsage>`。实现包括 OpenCode、Claude Code、Codex、Gemini CLI、Qoder、SCNet 等本地格式；`ConversationParser.streamMessages()` 平行提供会话消息流，二者处理的维度不同。会话解析器当前注册 10 个：`claude-code`、`cline`、`codebuddy`、`continue`、`crush`、`gemini-cli`、`goose`、`kilo`、`opencode`、`qoder`；它们各自固定扫描对应工具的本地目录，不通过构造参数传入根目录。用量缺失不表示某工具未安装，可能是路径、权限或记录格式不匹配。

`BaseUsageParser` 子类的字符串构造参数支持多个用户根目录，以逗号、分号或换行分隔，支持 `~` 和同级用户目录的 `~账号` 简写；无配置回退 `user.home`。多个目录串行处理，单目录异常记录告警并跳过，因此空流不能证明全部输入读取成功。SCNet 会读取 `.scnet/clusters` 和 `.scnet/chats` 两处记录；其它解析器有自己的目录规则。

统一 Token 口径：输入量包含缓存命中量，命中量不超过输入量；输出量与推理量分列，total 为输入量加可见输出量。`UsageFieldCompleter`、`PricingSyncer` 和 `UsagePricingReconciler` 处理字段补齐、价格同步及重新计价；解析不等于已经落库，宿主应订阅流、处理失败并保存结果。对大目录不要直接无界 `collectList()`。

## 技能、插件与 MCP 编辑器配置

- `SkillOnlineProvider` 查询技能市场：`skillsmp`、`skills-sh`、`github`、`clawhub`、`loophub`、`skillhub`、`mcpworld`；`SkillOfflineProvider` 有 43 个本地扫描器（按编辑器/CLI 名注册，如 `claude-code`、`cursor`、`vscode`、`windsurf`、`opencode`、`qoder`），完整清单见 `META-INF/services/...SkillOfflineProvider`。市场搜索结果与本地安装结果分别读取。
- `PluginOnlineProvider` 处理在线插件目录：`open-vsx`、`vscode-marketplace`、`github-plugins`、`clawhub-plugins`、`skillhub-plugins`；`PluginOfflineProvider` 有 12 个本地扫描器：`claude`、`trae-cn`、`trae`、`vscode`、`cursor`、`windsurf`、`cline`、`roo-code`、`kilo-code`、`copilot`、`zed`、`openclaw`。
- `McpProvider` 注册 22 个提供者，按 `getExtensions()` 枚举：`agent-browser`、`brave-search`、`chrome-devtools`、`context7`、`fetch`、`filesystem`、`firecrawl`、`git`、`memory`、`notion`、`playwright`、`puppeteer`、`sequential-thinking`、`slack`、`sqlite`、`time`、`skillsmp`、`skills-sh`、`github`、`package-manager`、`fastsh`，以及编辑器配置入口 `datasearch`。其中 `fastsh` 不是 npm 安装器：它拉起本机原生 `fastsh.exe mcp`（Rust 常驻进程，见 https://github.com/QwinkleTee/fastsh），经通用 stdio 客户端（`StdioMcpClient`，位于 `utils-support-common-starter` 的 `ai.mcp` 包）真实执行 `run`/`run_batch`/`session` 三个工具；可执行文件按系统属性 `fastsh.exe`、环境变量 `FASTSH_EXE`、`%LOCALAPPDATA%\fastsh\fastsh.exe`、PATH 顺序解析，根目录围栏走 `fastsh.root`/`FASTSH_ROOT`（最终拼为 `mcp [--root <目录>]`）。真实链路由 `FastshMcpProviderTest` 覆盖：本机装有 fastsh 时真拉起、真握手并调用 `run`/`run_batch`/`session`，未装时以 `assumeTrue` 计 skipped（不伪造通过）。
- `AgentEditorProvider` 读取 MCP 配置、列出已安装编辑器、生成连接配置，并可显式安装/卸载配置；`autoBind()` 绑定音乐和视频 SPI，不会自动启动外部 MCP 服务。
- `ModelsDevIndicator`（`ChatClientIndicator`，委托 common 的 `ModelsDevChatClientIndicator`）与 `ModelMetricsProvider` 的四个适配 `modelsdev`、`openrouter`、`vercel`、`artificialanalysis` 提供模型目录/价格信息；价格字段已是 USD / 百万 Token。目录快照不证明某模型在用户渠道中可用，也不代替真实推理或账单。
- `ai.chat.pricing.ModelPricingProvider` 注册了 `datasearch`（`DataSearchModelPricingProvider`）：把各 `ModelMetricsProvider` 的目录合并成常驻定价索引，按 `(provider, model)` 查询；模型标识支持折叠匹配（剥掉厂商前缀与 `-_.:` 分隔符），`名称:free` 与 `名称-free` 视为同一免费档并按 0 价出账。

技能和插件的市场源、本地扫描器都是 SPI，先用名称枚举再取实现：

```java
import com.chua.common.support.datasearch.skill.spi.SkillOnlineProvider;
import com.chua.common.support.datasearch.skill.spi.SkillOfflineProvider;
import com.chua.common.support.datasearch.plugin.spi.PluginOnlineProvider;
import com.chua.common.support.datasearch.plugin.spi.PluginOfflineProvider;
import com.chua.common.support.spi.ServiceProvider;

System.out.println(ServiceProvider.of(SkillOnlineProvider.class).getExtensions());
System.out.println(ServiceProvider.of(SkillOfflineProvider.class).getExtensions());
System.out.println(ServiceProvider.of(PluginOnlineProvider.class).getExtensions());
System.out.println(ServiceProvider.of(PluginOfflineProvider.class).getExtensions());

var clawHub = ServiceProvider.of(SkillOnlineProvider.class).getExtension("clawhub");
```

市场源和本地扫描器可以同时存在，结果分别读取；换市场只改 SPI 名。

`AgentEditorProvider` 是编辑器配置的**辅助门面**，不是 SPI：它负责聚合各编辑器的 MCP 配置路径、安装/卸载和 `autoBind()`。这类“跨多个 SPI 的编排”由专门类承担，业务不应自己拼各编辑器的配置文件路径。

```java
import com.chua.common.support.datasearch.agent.AgentEditorProvider;

var editors = new AgentEditorProvider();
System.out.println(editors.listInstalled());
System.out.println(editors.readAllMcpConfigs());
```

`installTo/installToAll/uninstallFrom` 会改写本地编辑器配置，使用前应确认目标目录与合并行为。读取出的配置也可能含令牌，不应直接写入共享日志。外部 MCP 安装器还可能依赖 Node、Python 或包管理器，不能视为引入依赖就安装完成。

## 离线回归入口

POM 的 `verify-fixtures` profile 绑定了四项离线自检：

```bash
cd utils-support-datatask-parent/utils-support-datasearch-starter
mvn -o verify -Pverify-fixtures
```

| execution | 校验范围 |
| --- | --- |
| `verify-video-spi` | 视频与字幕 SPI 登记、名称反查、封禁名单行为 |
| `verify-music-spi` | `tx` / `netease` 源登记、名称与编码 |
| `verify-scnet-usage` | SCNet 双目录夹具、compaction、缓存/推理拆分、耗时、去重与全零剔除 |
| `verify-multihome-usage` | 多根目录解析、去重、目录异常隔离与聚合行为 |

单项可用 `mvn -o test-compile exec:java@run-video-spi-test`，其余 execution 为 `run-music-spi-test`、`run-scnet-usage-test`、`run-multihome-usage-test`。profile 默认关闭；自检通过只证明对应离线夹具，不证明在线源、浏览器挑战或本机所有工具格式都可用。本次文档核对不启动浏览器，也不调用这些在线源。

返回 [数据任务目录](../README.md) / [完整目录](../../README.md)。
