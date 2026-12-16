# utils-support-jvppeteer-starter

Jvppeteer 浏览器自动化：URL 截图、长截图、页面加载等待 + 爬虫浏览器渲染抓取/解析 + 浏览器反代对话客户端

---

## 快速开始

### 1. 添加依赖

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-jvppeteer-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

---

## 功能概览

| 类/接口 | 说明 |
|---------|------|
| `JvppeteerScreenshot` | Jvppeteer 截图工具，支持视口截图、整页长截图、等待选择器、时区/语言/请求头配置。 |
| `JvppeteerFetcher` | Jvppeteer 浏览器渲染抓取器。 (SPI: `jvppeteer`) |
| `JvppeteerParser` | Jvppeteer 浏览器渲染解析器。 (SPI: `jvppeteer`) |
| `JvppeteerSupport` | 定位、启动和关闭 Chromium，可追加启动参数和操作间隔。 |
| `PupperBrowserEngine` | 通用 `BrowserEngine` 适配器。 (SPI: `pupper`、`jvppeteer`) |
| `QwenProxyChatClient` | 通义千问逆向代理对话客户端，Cookie 认证。 (SPI: `jvppeteer-qwen-proxy`) |
| `DoubaoProxyChatClient` | 豆包逆向代理对话客户端，Cookie 认证。 (SPI: `jvppeteer-doubao-proxy`) |

截图和爬虫提供与 Playwright 模块相近的入口；对话 SPI 使用 `jvppeteer-` 前缀，爬虫 SPI 使用 `jvppeteer`，通用浏览器 SPI 使用 `pupper` / `jvppeteer`。不同 SPI 接口的同名实现分别解析。

通用浏览器适配器已与 `cdp` 引擎对齐：页面导航（含 `navigateEarly` / `goBack` / `goForward` / `reload`）、标题、HTML、脚本求值、请求头、`setCookies` / `setCookiesForUrl` / `cookies()` / `clearCookies`、`waitForResponse`、`fetchStream`（页面内 `fetch` 分片回传，事件协议与 `cdp` 一致）、输入族（`click(x,y)` / `type` / `pressKey` / `insertText`）、鼠标族（`mouseMove` / `mouseDown` / `mouseUp` / `mouseWheel`）、`onDialog`（换处理器自动替换旧监听）、`addInitScript`、`bringToFront`、`warmFrame` 与 `startScreencast`（CDP `Page.startScreencast`，推流参数与 `cdp` 引擎共用 `chua.browser.screencast.*`），`screenshot(boolean)` 区分视口与整页（`fullPage` 生效）。

---

## 浏览器定位

按以下顺序自动查找 Chromium 内核浏览器：

1. 显式传入 `executablePath`
2. 系统属性 `-Djvppeteer.executablePath=/path/to/chrome`
3. 环境变量 `JVPPETEER_EXECUTABLE_PATH` / `CHROME_PATH` / `CHROME_BIN` / `INCEPTION_CHROME`
4. 常见安装路径（Chrome / Edge / Chromium）
5. Playwright 浏览器缓存（`ms-playwright/chromium-*`）
6. jvppeteer 自身缓存（`~/.cache/jvppeteer`）

全部找不到时由 Jvppeteer 尝试下载，需允许网络访问和缓存目录写入。

## 截图与长截图

```java
import com.chua.jvppeteer.support.screenshot.JvppeteerScreenshot;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

Files.createDirectories(Path.of("temp/screenshots"));
JvppeteerScreenshot.screenshot("https://example.com", "temp/screenshots/viewport.png");
JvppeteerScreenshot.fullPageScreenshot("https://example.com", "temp/screenshots/full.png",
        config -> config.setViewportWidth(1440)
                .setViewportHeight(900)
                .setWaitSelector("body")
                .setWaitTimeout(30_000)
                .setLocale("zh-CN")
                .setTimezoneId("Asia/Shanghai")
                .setExtraHttpHeaders(Map.of("Accept-Language", "zh-CN")));
```

`screenshot(String, String)` 和带 `Consumer<ScreenshotConfig>` 的重载截取视口；`fullPageScreenshot` 的同类重载预设 `fullPage=true`。每次调用都会启动并在结束时关闭浏览器，失败抛 `RuntimeException`；连续大批截图可自行管理浏览器，避免反复启动。输出父目录由调用方准备。

## 抓取与解析

抓取器和解析器都按 SPI 取，SPI 名同为 `jvppeteer`：

```java
import com.chua.common.support.spi.ServiceProvider;
import com.chua.crawler.support.SpiderFetcher;
import com.chua.crawler.support.SpiderParser;
import com.chua.crawler.support.model.SpiderRequest;
import com.chua.jvppeteer.support.spider.JvppeteerFetcher;
import com.chua.jvppeteer.support.spider.JvppeteerParser;

// 枚举当前可用的抓取器 / 解析器；包含 jvppeteer
System.out.println(ServiceProvider.of(SpiderFetcher.class).getExtensions());
System.out.println(ServiceProvider.of(SpiderParser.class).getExtensions());

SpiderFetcher fetcher = ServiceProvider.of(SpiderFetcher.class).getNewExtension("jvppeteer");
SpiderParser parser = ServiceProvider.of(SpiderParser.class).getNewExtension("jvppeteer");
try {
    var response = fetcher.fetch(SpiderRequest.builder().url("https://example.com").build());
    if (response.getError() != null) {
        throw new IllegalStateException(response.getError());
    }
    var result = parser.parse(response);
    if (result != null) {
        System.out.println(result.getTitle());
        System.out.println(result.getText());
    }
} finally {
    // SPI 接口未声明 close；两个实现各自提供 close()，按实现类型释放浏览器
    if (fetcher instanceof JvppeteerFetcher jf) {
        jf.close();
    }
    if (parser instanceof JvppeteerParser jp) {
        jp.close();
    }
}
```

`fetch(SpiderRequest)` 打开 URL，设置请求头，等待网络空闲并额外等待 1000ms 后取 HTML；导航超时为 60_000ms。正常渲染后响应包装器固定填 `statusCode=200`，它不是源站 HTTP 状态；异常返回 `statusCode=0` 和 `error`。`parse(SpiderResponse)` 将已有 HTML 交给新页面重新渲染，提取标题与正文；空内容或渲染失败返回 `null`，`supportedContentTypes()` 返回 `text/html`、`application/xhtml+xml`。解析结果的 `html` 保存输入内容，不能当作二次渲染后的 DOM 快照。

SPI 接口没有 `close()`，但实现持有真实浏览器进程；不做释放会留下 Chromium 子进程。上例按实现类型关闭，这是 SPI 契约缺口下的必要收尾，不代表业务应直接依赖实现。`JvppeteerSupport.closeQuietly(browser)` 可关闭共享浏览器；两个实现都有接收已有 `Browser` 的构造器，但它们的 `close()` 仍会关闭传入的浏览器，共享实例时由调用方统一安排关闭顺序。

通用浏览器 SPI `BrowserEngine` 的注册名是 `pupper` 和 `jvppeteer`：

```java
import com.chua.common.support.browser.BrowserEngine;
import com.chua.common.support.browser.BrowserOptions;
import com.chua.common.support.spi.ServiceProvider;

BrowserEngine engine = ServiceProvider.of(BrowserEngine.class).getNewExtension("pupper");
if (engine != null) {
    try (var page = engine.openPage(new BrowserOptions().setHeadless(true).setWidth(1280).setHeight(900))) {
        page.navigate("https://example.com");
        System.out.println(page.title());
    } finally {
        engine.close();
    }
}
```

该适配器的能力与上文「快速开始」中描述一致；脚本求值同时接受表达式与多语句脚本（内部显式按字符串求值，规避 jvppeteer 对含 `=>` 脚本的函数误判）。

---

## 反代对话客户端

```java
import com.chua.common.support.ai.chat.ChatClient;

try (ChatClient client = ChatClient.create("jvppeteer-qwen-proxy",
        System.getenv("QWEN_COOKIE"))) {
    String answer = client.model("qwen-plus").chatSync("你好");
    System.out.println(answer);
}
```

```java
try (ChatClient client = ChatClient.create("jvppeteer-doubao-proxy",
        System.getenv("DOUBAO_COOKIE"))) {
    String answer = client.model("doubao-think").chatSync("你好");
    System.out.println(answer);
}
```

Cookie 通过 `appKey` 传入。这两个客户端沿用 playwright-starter 的站点协议实现，
区别仅在浏览器驱动层（Jvppeteer 代替 Playwright）。

---

## 配置说明

没有 Spring 配置绑定；浏览器、网络、输出路径和站点会话仍由调用方准备。上述 Cookie 环境变量是示例读取方式，不是模块自动读取的配置。

`ScreenshotConfig` 通过同名 `setXxx` 方法配置，setter 返回当前配置对象：

| 字段 | 默认值 | 含义 |
| --- | --- | --- |
| `viewportWidth` / `viewportHeight` | 1280 / 720 | 视口像素尺寸 |
| `fullPage` | false | 是否截取整页 |
| `waitSelector` | null | 非空时等待该元素，否则等待网络空闲 |
| `waitTimeout` | 30_000 | 选择器等待超时，毫秒；不修改导航超时 |
| `extraWaitMillis` | 0 | 就绪后额外等待时间 |
| `locale` | `zh-CN` | 追加浏览器语言启动参数 |
| `timezoneId` | null | 不设置时使用浏览器默认时区 |
| `baseUrl` | 调用的 URL | 可在配置回调中覆盖实际访问地址 |
| `extraHttpHeaders` | null | 页面请求头 |
| `slowMo` | 0 | 每步操作间隔，毫秒 |
| `executablePath` | null | 不设置时按上述路径顺序查找 |

截图导航超时固定为 60_000ms；无选择器时网络空闲窗口为 500ms、等待上限 30_000ms。解析器网络空闲窗口同为 500ms、上限 30_000ms。`JvppeteerSupport.launch()` 默认无头模式；`launch(boolean, String, List<String>, Integer)` 可指定可执行文件、追加启动参数与操作间隔；`locateExecutable()` 只定位文件，找不到返回 `null`；`closeQuietly(Browser)` 忽略关闭异常。

---

## 依赖关系

```
utils-support-jvppeteer-starter
├── utils-support-common-starter
├── utils-support-crawler-starter
└── io.github.fanyong920:jvppeteer
```
