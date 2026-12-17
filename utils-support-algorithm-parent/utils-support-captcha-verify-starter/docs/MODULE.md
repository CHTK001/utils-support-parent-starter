模块：utils-support-captcha-verify-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-algorithm-parent/utils-support-captcha-verify-starter｜构建：pom.xml｜最后更新：2026-12-17

## 1. 模块说明

- 一句话定位：第三方人机验证（行为验证码）的服务端校验模块——把前端验证码组件的一次性凭证换成服务商结论，给登录/发信等业务点做前置校验。
- 依赖方向：上游 `utils-support-common-starter`（HTTP 客户端 `ClientRequest/HttpClientFactory`、`Json/JsonNode`、`DigestUtils`）；下游 `spring-support-common-starter`（装配 `ThirdPartyCaptchaService`）、`spring-api-support-common-system-starter`（登录/发信闸门）。
- 边界：归属本模块的是「凭证 → 服务端结论」这一步，以及四家服务商的签名与结果解析；**不归属**验证码出题、前端 widget、登录业务编排、打码平台客户端（见 §7 与规则.md R1/R2）。
- 装配入口：SPI 索引 `META-INF/extensions/com.chua.captcha.verify.CaptchaVerifier`（4 条实现，10 个别名），门户 `CaptchaVerifiers`。
- 协作契约：提供 SPI `com.chua.captcha.verify.CaptchaVerifier`；消费 SPI 无（只用 `ServiceProvider.of(CaptchaVerifier.class)` 取自己的实现）。
- 与相邻模块的协作：spring 侧只依赖门户 `CaptchaVerifiers.verify(...)` 与三个数据载体，不直接 import 任何实现类；配置由调用方用 `CaptchaVerifyConfig` 传入，本模块不读环境变量与配置文件。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 统一验证门户 `Verifications`（graphical / totp / 四家第三方，一次调用完成分派） | 支持 | `Verifications.verify/ types/ supports`；`VerificationsTest`（11 项：类型齐全、图形通过/过期/一次性、TOTP 当前窗与容差窗、第三方路由、未知类型） |
| 图形验证码服务端校验（答案存存储，客户端只拿 key） | 支持 | `support/GraphicalVerification` + `CaptchaCodeStore`；测试 `graphicalPassesAndIsOneShot` 等 4 项 |
| 动态口令 TOTP 校验（±窗口容差，零依赖外部服务） | 支持 | `support/TotpVerification`（`DefaultTotpGenerator`）；测试 `totpAcceptsCurrentAndAdjacentWindows` 等 2 项 |
| 图形验证码答案存储（内存默认实现，可被宿主覆盖） | 支持 | `MemoryCaptchaCodeStore`（TTL + 容量淘汰）；测试 `memoryStoreEvictsAndPurges` |
| 阿里云验证码 2.0 服务端校验（VerifyIntelligentCaptcha，ACS3-HMAC-SHA256） | 支持 | `support/AliyunCaptchaVerifier`；`CaptchaVerifiersTest.aliyunPassesWhenVerifyResultTrue/aliyunFailsWhenVerifyResultFalse`（桩服务断言 Action/Version/CaptchaVerifyParam/SceneId 与授权头） |
| 极验 4 代服务端校验（sign_token = HMAC-SHA256(lot_number, captcha_key)） | 支持 | `support/GeetestCaptchaVerifier`；测试 `geetestSignsLotNumberWithCaptchaKey`、`geetestFailsWhenProviderRejects`、`geetestRejectsIncompleteTokenWithoutCallingProvider` |
| 腾讯云验证码服务端校验（DescribeCaptchaResult，TC3-HMAC-SHA256） | 支持 | `support/TencentCaptchaVerifier`；测试 `tencentPassesWhenCaptchaCodeIsOne`（断言 TC3 授权头与数字型 CaptchaAppId）、`tencentFailsWhenCaptchaCodeNotOne` |
| Cloudflare Turnstile 服务端校验（siteverify） | 支持 | `support/TurnstileCaptchaVerifier`；测试 `turnstilePassesWhenSiteverifyReturnsSuccess`（含 remoteip）、`turnstileFailsWithErrorCodesInMessage` |
| 门户统一失败语义（空凭证/未注册/缺配置/HTTP 非 2xx/异常都转失败结果） | 支持 | `CaptchaVerifiers.verify`；测试 `emptyTokenFailsWithoutCallingProvider`、`unsupportedProviderFailsWithReadableCode`、`httpErrorBecomesFailureInsteadOfException`、`missingCredentialBecomesReadableFailure` |
| 服务地址覆盖（私有化/代理/测试） | 支持 | 各实现读 `CaptchaVerifyConfig.KEY_ENDPOINT`；全部测试用本机 `HttpServer` 桩验证 |
| 出网代理与超时 | 支持 | `CaptchaVerifyConfig.connectTimeout/readTimeout/proxyHost/proxyPort` → `VerifyHttp.post` |
| 其它服务商（易盾、hCaptcha、reCAPTCHA 等） | 不支持 | 无实现；需要时按 §3 实现 SPI 并登记索引 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.captcha.verify.CaptchaVerifier | aliyun / aliyun-captcha / captcha2 | com.chua.captcha.verify.support.AliyunCaptchaVerifier | utils-support-captcha-verify-starter | 支持 | 索引登记 + `@Spi({"aliyun","aliyun-captcha","captcha2"})`；门户测试覆盖 |
| com.chua.captcha.verify.CaptchaVerifier | geetest / gt4 | com.chua.captcha.verify.support.GeetestCaptchaVerifier | utils-support-captcha-verify-starter | 支持 | 索引登记 + `@Spi({"geetest","gt4"})`；`supports("gt4")` 断言通过 |
| com.chua.captcha.verify.CaptchaVerifier | tencent / tcaptcha / qcloud | com.chua.captcha.verify.support.TencentCaptchaVerifier | utils-support-captcha-verify-starter | 支持 | 索引登记 + `@Spi({"tencent","tcaptcha","qcloud"})` |
| com.chua.captcha.verify.CaptchaVerifier | turnstile | com.chua.captcha.verify.support.TurnstileCaptchaVerifier | utils-support-captcha-verify-starter | 支持 | 索引登记 + `@Spi("turnstile")` |
| com.chua.captcha.verify.LoginVerification | graphical / image / captcha | com.chua.captcha.verify.support.GraphicalVerification | utils-support-captcha-verify-starter | 支持 | 索引 `META-INF/extensions/com.chua.captcha.verify.LoginVerification` + `@Spi({"graphical","image","captcha"})`；`VerificationsTest` 覆盖 |
| com.chua.captcha.verify.LoginVerification | totp / authenticator | com.chua.captcha.verify.support.TotpVerification | utils-support-captcha-verify-starter | 支持 | 同上索引 + `@Spi({"totp","authenticator"})`；`VerificationsTest` 覆盖 |

本模块不消费外部 SPI（源码只用 `ServiceProvider.of(CaptchaVerifier.class)` 与 `ServiceProvider.of(LoginVerification.class)` 取本模块实现）。

## 4. 任务：已完成

- ~~登录验证收敛：新增统一门户 `Verifications`（graphical / totp / 四家第三方）、`LoginVerification` SPI、`CaptchaCodeStore`（内存默认）与图形/TOTP 两个实现；spring 的 `/v1`、`/v2` 验证码端点、登录图形校验、两处 TOTP 校验全部改为调用门户~~（2026-12-17，证据：`mvn -o test` 26/26 `EXIT=0`（15 第三方 + 11 统一门户）；`spring-support-common-starter`、`spring-support-oauth-starter` `install` 与 `spring-api-support-common-system-starter` `compile` 均 `BUILD SUCCESS`）
- ~~新增第三方人机验证服务端校验模块（门户 + SPI + 阿里云/极验/腾讯云/Turnstile 四实现 + 门户测试）~~（2026-12-17，证据：`mvn -o test` 15/15 `EXIT=0`；`mvn -o compile` `BUILD SUCCESS`；spring 侧 `spring-support-common-starter`、`spring-api-support-common-system-starter` 消费编译通过）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 四家服务商的**真实凭据链路**未实测（缺账号与密钥）：当前测试用本机 HTTP 桩验证参数、签名串与结果解析，真实上线前需用控制台发放的密钥各跑一次，并核对阿里云 ACS3 的 body 参数口径（`Action/Version` 同时放 body 与 `x-acs-*` 头）是否被服务端接受。

## 7. 上下文说明（大任务后必更新）

- **登录验证收敛口径（2026-12-17）**：登录的三类验证只有这一处实现——图形验证码（`graphical`）、动态口令（`totp`）、第三方人机验证（`aliyun/geetest/tencent/turnstile`），统一入口 `Verifications.verify(type, request, config)`。spring 侧只保留薄适配（`LoginVerificationService` + 两个验证码签发端点）；新增验证方式 = 实现 `LoginVerification` 或 `CaptchaVerifier` 并登记索引，不要再去 system/oauth 里写第二份比对。
- **图形验证码语义已改**：`/v1/captcha`（common）与 `/v2/captcha`（system）不再把答案当 `verifyCodeKey` 回传、也不再写 `Access-Control-Captcha` 响应头；`verifyCodeKey` 现在是一次性标识，登录时客户端提交 `codeKey` + `securityCode`，服务端从 `CaptchaCodeStore` 取答案比对（通过后删除）。旧会话路径仍写入 session 供统计登录兼容。
- **答案存储选型**：默认 `MemoryCaptchaCodeStore`（单实例）；system 宿主提供 Redis 实现（键前缀 `captcha:code:`），多实例必须用共享存储，否则签发与校验落到不同节点会报「验证码已过期」。
- **TOTP 容差**：默认前后各 2 个 30 秒窗；system 两处调用按原行为传 `totpWindow=1`。Base32 密钥由业务从用户资料取，不要放日志。

- **关键类**：`CaptchaVerifiers`（门户）、`CaptchaVerifier`（SPI）、`CaptchaVerifyRequest/Result/Config`（数据载体）、`support/VerifyHttp`（HTTP/JSON 公共支撑）、四个 `support/*CaptchaVerifier`。
- **当前有效口径**：SPI 名称由框架统一大写（`extensions()` 返回 `ALIYUN/GEETEST/TENCENT/TURNSTILE`），门户 `normalize` 转大写后查找，别名大小写不敏感；实现必须无状态、无参构造（配置通过 `CaptchaVerifyConfig` 传入）。空凭证在门户层直接判 `EMPTY_TOKEN`，不发请求。
- **易踩坑**：
  - 阿里云 `captchaVerifyParam` 与腾讯 `ticket`、极验 `lot_number` 都是**一次性**的，业务侧只应在一个放行动作上校验一次；重复校验返回失败属服务商行为。
  - 腾讯 `CaptchaAppId` 必须是**数字**（JSON 里写成字符串会被拒）；`Host` 头不能手工设置（JDK HttpClient 拒绝 restricted header），签名里用 URL 主机名即可。
  - 极验 `sign_token` 的参数顺序是 `HMAC-SHA256(data=lot_number, key=captcha_key)`，与部分文档写法相反时以官方 v4 文档为准。
  - 本模块只做校验，不做缓存/防重放；一次性语义由服务商保证。
- **最近一次大任务结论**（2026-12-17）：新建本模块并接入 spring（common 装配 + system 登录/发信闸门）与前端 widget；编译、门户测试 15/15、前端定向类型检查（触碰文件 0 新增错误）通过；真实凭据链路待测。
