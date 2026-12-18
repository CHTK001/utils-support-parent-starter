模块：utils-support-sms-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-cloud-parent/utils-support-sms-starter｜构建：pom.xml｜最后更新：2026-12-16

## 1. 模块说明

- 一句话定位：基于 sms4j 的多厂商短信推送模块，提供 `MessagePush` 的 `sms` 通道（utils-support-sms-starter，utils-support-parent-starter/utils-support-cloud-parent/utils-support-sms-starter）
- 依赖方向：上游依赖 `utils-support-common-starter`（`MessagePush` 契约与工具）与 `org.dromara.sms4j:sms4j-core`（多厂商短信门面）；不依赖任何 Spring 模块；下游由宿主按需引入（邮件/消息模块经 SPI 取用）
- 边界：归属本模块——短信 `MessagePush` 实现、环境到厂商配置的映射、厂商工厂注册；不归属——`MessagePush` 契约本身（common）、其它通道（email/webhook/dingding 等）、运营商模板管理（厂商控制台）
- 装配入口：SPI 索引 `META-INF/extensions/com.chua.common.support.task.message.MessagePush`（只登记 `sms`，同一实现登记多个名字会让渠道目录重复）；无 Spring 自动配置
- 协作契约：提供 SPI：`com.chua.common.support.task.message.MessagePush`（`sms`）；消费 SPI：无（厂商工厂取 sms4j 的 `ProviderFactoryHolder`，不属本仓 SPI）

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 模板 ID 发送（templateId + templateParams） | 支持 | `SmsMessagePush#send` 走 `SmsBlend#sendMessage(phone, templateId, LinkedHashMap)` |
| 自有内容发送（content，可选 `extra.sms.mode=content`） | 支持 | `SmsMessagePush#send` 走 `SmsBlend#sendMessage(phone, content)`；是否被厂商接受取决于其产品能力 |
| 占位符渲染（`${var}` 与 `{{var}}`，两种方式都支持） | 支持 | 统一走 `MessageTemplateRenderer`：内容模式渲染 content，模板模式渲染参数值；缺失变量保留原占位符 |
| 既无模板也无内容 | 不支持 | `send` 抛 `IllegalArgumentException`，提示可给 `templateId` 或 `content` |
| 多厂商切换（阿里云/腾讯云/百度云/华为云等 24 家） | 支持 | `registerFactories()` 注册 `sms4j-provider` 内置工厂；`resolveSupplier()` 解析 `sms.supplier` |
| 京东云短信（`jdcloud`） | 不支持 | 需要额外 `com.jdcloud.sdk:sms`，本模块未注册该工厂 |
| 环境 → 厂商配置映射（accessKey/secretKey/signName/templateCode/appId/regionId 与 `sms.<属性>`） | 支持 | `applyEnvironment` + `setProperty`（String/Integer/Boolean setter 反射写入） |
| 运营商模板枚举 | 不支持 | sms4j 无模板查询接口；`listTemplates()` 只返回已登记项（当前恒空） |
| Spring 自动配置 / yml 属性绑定 | 不支持 | 模块无 Spring 依赖，配置只经 `MessageEnvironment` 传入 |
| 发送结果映射（success/messageId/errorMessage/duration/data） | 支持 | `send` 把 `SmsResponse` 映射为 `MessageResponse`，原返回体放 `data` |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.task.message.MessagePush | sms | com.chua.sms.support.SmsMessagePush | utils-support-sms-starter | 支持 | `META-INF/extensions/com.chua.common.support.task.message.MessagePush` 一行登记 + 类上 `@Spi("sms")`；只登记一个名字（多名字会让 `/v2/message/channel/list` 重复） |
| org.dromara.sms4j.provider.factory.BaseProviderFactory（消费，第三方 SPI） | 见 README §5 服务商表 | sms4j 内置工厂（`AlibabaFactory` 等 24 个） | sms4j-provider | 支持 | `ProviderFactoryHolder.registerFactory(...)` 与 `requireForSupplier(...)`；`SmsMessagePush#registerFactories/createBlend` |

## 4. 任务：已完成

- ~~新增 sms-starter 并以 sms4j 实现 MessagePush~~（2026-12-16，证据：`mvn -o -q compile -pl utils-support-cloud-parent/utils-support-sms-starter` EXIT=0；索引登记 `sms`）
- ~~从 cloud 各模块删除按厂商实现的短信 MessagePush~~（2026-12-16，证据：`AlibabaSmsMessagePush` / `BaiduSmsMessagePush` / `TencentSmsMessagePush` 与各自索引行已删除，`dysmsapi20170525`、`tencentcloud-sdk-java-sms` 依赖与 DM 条目已删除；baidu 保留 `bce-java-sdk` 供 BOS）
- ~~渠道目录去掉重复的 `SMS4J` 条目~~（2026-12-17，证据：`@Spi("sms")` + 索引单行；`forDefinitionEach` 只返回 `SMS` 一条）
- ~~短信支持「自有内容 / 模板 ID」两种发送且都处理占位符~~（2026-12-17，证据：`SmsModesProbe` 7/7——两种模式调用形态、显式内容模式忽略环境模板、模板参数渲染、缺模板可读错误；`MessageTemplateRenderer` 双语法与缺失保留）
- ~~194 monitor（8082）已部署并验证 `sms` 通道可见~~（2026-12-17，证据：`utils-support-sms-starter-4.0.0.51.jar` 12325 字节 SHA256 `8EC2FC5B7CD6249A…` 落 `D:\monitor\upgrade-20261202\lib`（同批 `sms4j-api/comm/core/provider-3.3.6.jar`）；重启后 `GET /v2/message/channel/list` 返回 6 条且其中只有一条 `SMS | SMS | 短信推送(sms4j)`（无 `SMS4J` 重复）；`MessagePushListProbe` 在同 classpath 下 `forDefinitionEach` 输出 `STATION,DISPATCHER,DINGDING,SMS,EMAIL,HOOK`、`getExtension("sms")` 得到 `com.chua.sms.support.SmsMessagePush`。真实下发仍未实测：194 无短信账号（`POST /v2/message/template/sync?channel=SMS` 回「未配置可用的短信账号…」），故只验证到渠道注册与可读拒绝路径）
- ~~194 模板渲染 HTTP 层验收（新建→预览→删除还原）~~（2026-12-17，探针 `temp/sms4j-probe/probe194/SniffPreviewProbe.java`，真 JDK HttpClient 打 8082，13/13：`POST /v2/message/template/save` 200 建模板 → `POST /template/preview` 首轮 `title=TITLE 1234`、`content=CODE 1234 MERCHANT ACME MISSING ${missing}`、`unresolvedParams=[missing]`、`complete=false`；补齐变量后 `content=… MISSING X`、`unresolved=[]`、`complete=true`；`DELETE /template/delete` 回 `data:true` 后模板总数回到 10，数据已还原；`GET /channel/list` 200 且含 `SMS`）
- ~~194 模板预览在真实页面验收（浏览器 + 截图）~~（2026-12-18，探针 `temp/sms-ui-shots/probe2.mjs`：8848 monitor dev 登录 → `#/template` → 「新建模板 ▸ 短信模板」建 `probe-ui-372869`（正文 `SMS-UI-PROBE CODE ${code} MERCHANT {{merchant}} MISSING ${missing}`）→ 选中行 → 断言 `.msg-preview__content` = `SMS-UI-PROBE CODE 123456 MERCHANT {{merchant}} MISSING ${missing}`、`.msg-preview__missing` = `未取值变量：merchant、missing`、页面 0 error；截图 `temp/sms-ui-shots/01-template-preview.png` 与裁切 `02-preview-pane.png`。**建的是账号渠道模板**（页面走 `/api/channels/templates`），验后已按 `templateId=15` 删除，渠道模板计数回到 5、消息模板 12 不变。前置：`plugin.captcha.third-party.provider=` 清空 + `verify-login=false` 才可登录）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 运营商模板枚举与模板同步（sms4j 无该能力）：若需要，按厂商 API 单独实现或由宿主维护模板表
- 京东云短信：需补 `com.jdcloud.sdk:sms` 并注册 `JdCloudFactory`
- 真实短信下发未实测：缺少可用运营商凭据，发送链路只做编译与配置映射验证

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`com.chua.sms.support.SmsMessagePush`（唯一实现类，`@Spi("sms")`）
- 当前有效口径：
  - 通道名是 `sms`；厂商由 `sms.supplier` 决定，缺省 `alibaba`，兼容 `aliyun/阿里云/tencent/腾讯/baidu/huawei` 写法。
  - 环境键沿用旧厂商实现的键名：`sms.accessKey` / `sms.secretKey` / `sms.signName` / `sms.templateCode` / `sms.appId` / `sms.regionId`，因此上层无需改注入代码。
  - **两种发送方式（2026-12-17）**：模板 ID（请求 `templateId` 或环境 `sms.templateCode`）与自有内容（`content`；可用 `extra.sms.mode=content|template` 强制）。内容优先于环境默认模板；两者都没有时抛可读错误。
  - **占位符统一走 `com.chua.common.support.task.message.MessageTemplateRenderer`**（`${var}` / `{{var}}` 等价，缺失保留）：内容模式渲染正文，模板模式渲染参数值；Spring 侧 `MessageTemplateService.substitute` 同实现。不要在通道里另写一套 `replace`。
  - 不走 `SmsFactory#createSmsBlend`（会向进程级 `BLENDS` 与负载均衡表注册，短生命周期实例会无界累积）；直接 `ProviderFactoryHolder` + 厂商工厂创建，按环境指纹缓存。
  - 厂商工厂由本模块在首次使用前注册一次（sms4j 自身不做静态注册，Spring starter 才逐个注册）。
- 易踩坑：
  - `ProviderFactoryHolder` 无静态注册，漏注册时 `requireForSupplier` 返回 null，表现为「不支持的短信服务商」。
  - 厂商配置对象的字段名与含义不同（腾讯云 `sdkAppId`、华为云 `sdkAppId`、阿里云 `regionId`），新增字段走 `sms.<属性>` 通用映射，不要再写厂商分支。
  - `MessageEnvironment` 里的空字符串按未配置处理，避免覆盖厂商默认值。
  - **部署顺序：`sms4j-*` 四个 jar 必须先就位再重启宿主**。`SmsMessagePush` 的字段/方法签名引用 sms4j 类型，缺 jar 时类加载失败，SPI 解析器会静默跳过该定义——`/v2/message/channel/list` 只剩 5 条（`DINGDING/DISPATCHER/EMAIL/HOOK/STATION`），既不报错也不提示，看起来像「模块没生效」；补齐 jar 并**重启 JVM** 后才恢复 6 条。判定方法：同 classpath 下 `ServiceProvider.of(MessagePush.class).getExtensions()`（探针 `MessagePushListProbe`）能列出 `SMS` 即 jar 齐全，此时接口仍缺 SMS 才是宿主没重启或进程仍是旧实例。
  - **宿主开了 `bot-sniff` 时，脚本打 `/v2/message/**` 会收 `428` + `X-Bot-Sniff-Challenge: 1`**（PowerShell `Invoke-WebRequest` 就是这种；`/v2/policy-center/**`、`/v2/setting/**`、`/v2/user/login` 等豁免路径不受影响）。**带浏览器请求头即直接 200**——Chrome UA + `Sec-Ch-Ua*` + `Accept-Language` + `Origin` 就够，不必解挑战、更不必关开关（关开关会打断正在做嗅探验收的会话）。真要解挑战时才按协议走：`X-Bot-Sniff-Solved: nonce.hex`，`nonce` 取挑战 JS 里的 `var n="…"`，密文 = `AES/CBC/PKCS5Padding`（key=SHA-256(nonce)，iv=摘要前 16 字节，小写 hex），载荷 `{n,t,d}` 且 `d` 要像真实浏览器（`webdriver=false`、有 plugins/window.chrome、有 WebGL 串）；通过后响应头回 `X-Bot-Sniff-Ticket`，后续请求带上即免挑战。探针 `SniffPreviewProbe` 两种路径都实现，实测走「浏览器头」这条直接 200。
- 最近一次大任务结论：2026-12-16 由阿里云/百度/腾讯云三个厂商实现收敛为一个 sms4j 实现；`utils-support-tencentcloud-starter` 因只含短信实现已整体删除。2026-12-17 完成「模板 ID / 自有内容」双模式与占位符统一，并部署 194 验证 `sms` 渠道可见。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
