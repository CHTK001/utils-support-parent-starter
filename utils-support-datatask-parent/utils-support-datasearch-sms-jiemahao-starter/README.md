# utils-support-datasearch-sms-jiemahao-starter

「接码号」（jiemahao.com）虚拟号码接码实现：Playwright 真实浏览器通过 Cloudflare Turnstile 后读取短信与验证码，并实现 `PolledDirectory` 供号码变化轮询。SPI 名 `jiemahao`。

## 定位

`SmsCodeProvider` 契约（`listPhones` / `randomPhone` / `fetchMessages`）与短信模型在 `utils-support-datasearch-starter`；本模块是**可选实现**，只有显式引入才会注册：

- datasearch 核心不含 Playwright 依赖；
- 未引入本模块时 `jiemahao` 不在 SPI 目录里，核心启动不受影响。

## 安装

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-datasearch-sms-jiemahao-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

依赖 `utils-support-datasearch-starter`（接码契约与短信模型）、`utils-support-playwright-starter`（浏览器自动化）、`utils-support-common-starter`（`HttpClientFactory` / `Wraps` / 目录轮询）、`org.jsoup:jsoup`（列表页解析回退）。

## 使用

```java
import com.chua.common.support.datasearch.sms.spi.SmsCodeProvider;
import com.chua.common.support.spi.ServiceProvider;

SmsCodeProvider provider = ServiceProvider.of(SmsCodeProvider.class).getExtension("jiemahao");

List<SmsPhoneInfo> all = provider.listPhones();       // 全部可用号码
SmsPhoneInfo one = provider.randomPhone();            // 契约默认方法：随机取一个
List<SmsMessageInfo> msgs = provider.fetchMessages(one); // 该号码收到的短信（含验证码）
```

`fetchMessages` 的流程：Playwright 打开 `sms/?phone=XX` → 等待 Turnstile token（`input[name=cf-turnstile-response]` 长度 > 20）→ 未通过则在 `challenges.cloudflare.com` iframe 内点复选框 → 点「查看短信」→ 抓 `.direct-chat-msg` 并解析验证码。

验证码识别顺序：中文 `验证码：123456` → 英文 `code/otp` 附近的 4~8 位数字 → 正文中任意 4~8 位独立数字段；都匹配不到留空。

## 轮询监听（PolledDirectory）

```java
PolledDirectory directory = (PolledDirectory) provider;
directory.addListener(new PolledListener() {
    public void onModify(WatcherEvent event, EventObserver observer) {
        if (observer.getSource() instanceof SmsPhoneMessage pm) {
            // pm.getPhone() + pm.getMessages()
        }
    }
});
directory.start(new DirectoryPollerEnvironment(
        Set.of(WatcherEvent.CREATE, WatcherEvent.MODIFY, WatcherEvent.DELETE), 30, TimeUnit.SECONDS));
```

- 快照按「槽位 ID → `更新时间|备注` 哈希」比对；站点只给相对时间文本（如「2 小时前」），所以文本变化即视为号码状态变化。
- `CREATE` / `MODIFY` 立即分发事件（携带已有缓存短信），短信抓取放后台虚拟线程（`SmsFetch`）；同一号码 30 秒内只抓一次。
- 快照中消失的号码发 `DELETE`。
- `close()` 释放自有轮询执行器、清快照与缓存、关闭 Playwright 浏览器；关闭后 `start` 抛 `IllegalStateException`。

## 可配系统属性

| 属性 | 缺省 | 作用 |
| --- | --- | --- |
| `jiemahao.turnstile.wait` | `30` | 手动 `fetchMessages` 等待 Turnstile token 的秒数（监听场景内部用 12 秒） |
| `jiemahao.browser.executable` | 空（用 Playwright 自带 Chromium） | 指定浏览器可执行文件 |

浏览器启动参数固定为 headless + `--disable-blink-features=AutomationControlled`、`--no-sandbox`、`--disable-dev-shm-usage`，上下文 `zh-CN`、1280×900、桌面 Chrome UA。

## 发现方式

接口所在包是 `com.chua.common.support.datasearch.sms.spi`，实现类在其子包 `...sms.spi.playwright`：

- 靠**同包递归扫描**（`SamePackageServiceResolver` 从接口包及子包加载 `isAssignableFrom` 且非抽象的类），本模块没有独立的 `META-INF/extensions` 索引文件；
- 别名来自类上的 `@Spi("jiemahao")`；
- 因此实现类必须留在接口包目录树下，挪包会静默失联。

## OSGi 打包

`-Posgi` 产出 classifier `osgi` 的 bundle：

- `Bundle-SymbolicName: utils-support-datasearch-sms-jiemahao`；
- `Bundle-ClassPath: .,lib/jsoup-<version>.jar`（Jsoup 随包，避免宿主再装）；
- `DynamicImport-Package: *`（Playwright 等由宿主或既有 bundle 提供）。

## 限制与未实测

- **Turnstile 可能拦数据中心 IP / 自动化环境**：未通过时 `fetchMessages` 返回空列表并告警，不伪造短信；本机/机房出口是否可通过取决于 Cloudflare 判定。
- 站点 DOM 选择器（`div.tagslist ul li`、`.direct-chat-msg`、`button.sms-submit`）随站点模板变化而失效，需要同步维护。
- 模块内无自动化测试；本轮也未对线上站点做真实抓取验收，**真实链路未实测**。
- 号码与短信来自第三方免费平台，可用性、隐私与合规风险由使用方自行评估。

## 构建

```bash
mvn -o -pl utils-support-datatask-parent/utils-support-datasearch-sms-jiemahao-starter -am compile -DskipTests
mvn -o -pl utils-support-datatask-parent/utils-support-datasearch-sms-jiemahao-starter -Posgi -DskipTests package   # 生成 osgi bundle
```

返回 [数据任务分组](../README.md)。
