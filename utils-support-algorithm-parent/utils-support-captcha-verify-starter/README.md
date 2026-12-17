# utils-support-captcha-verify-starter

> 第三方人机验证（行为验证码）的**服务端校验**模块：把前端验证码组件拿到的一次性凭证，换成服务商的服务端结论。
> 内置阿里云验证码 2.0、极验 4 代、腾讯云验证码、Cloudflare Turnstile 四家实现，统一经门户 `CaptchaVerifiers` 按名取用。
>
> 版本：`4.0.0.51`｜JDK：`25`（`maven.compiler.release=25`）｜包名：`com.chua.captcha.verify`

---

## 1. 它是什么 / 不是什么

| 维度 | 是 | 不是 |
| --- | --- | --- |
| 定位 | 第三方验证码的**服务端二次校验**（凭证 → 通过/不通过） | 不是验证码出题、不是前端 widget、不是打码平台客户端 |
| 抽象 | `CaptchaVerifier`（SPI）+ `CaptchaVerifiers`（门户）+ `CaptchaVerifyRequest/Result/Config` | 不含登录业务、不含拦截器、不依赖 Spring |
| 实现 | 阿里云（ACS3-HMAC-SHA256）、极验 4（`sign_token`）、腾讯云（TC3-HMAC-SHA256）、Turnstile（siteverify） | 源码未提供京东/网易易盾等其它服务商 |
| 依赖 | 仅 `utils-support-common-starter`（HTTP 客户端、JSON、摘要） | 无数据库、无 Controller、无自动装配 |

**判断口径**：

- 需要「把前端验证码结果交给服务商换服务端结论」→ 用本模块。
- 需要「打码平台解出别人的验证码」→ 用 `utils-support-captcha-starter`（`CaptchaParser`，别名 `yescaptcha` / `captcha-run`）。
- 需要「自己出题自己校验」→ 用 `spring-support-common-starter` 的图形验证码（`/v1/captcha`）。

---

## 2. 核心 API

| 需求 | 入口 |
| --- | --- |
| 已注册的服务商 | `CaptchaVerifiers.extensions()`（框架统一大写：`ALIYUN/GEETEST/TENCENT/TURNSTILE`） |
| 是否支持某服务商 | `CaptchaVerifiers.supports("geetest")` |
| 取实现（未注册抛明确异常） | `CaptchaVerifiers.get("tencent")` |
| 校验（推荐，异常与空凭证都转成失败结果） | `CaptchaVerifiers.verify(provider, request, config)` |
| 构造请求 | `new CaptchaVerifyRequest(token, clientIp)` / `CaptchaVerifyRequest.of(token)` |
| 构造配置 | `CaptchaVerifyConfig.of(Map.of("secretKey", "..."))` |

`verify` 的结果码：`PASS` / `EMPTY_TOKEN` / `UNSUPPORTED` / `BAD_TOKEN` / `BAD_CONFIG` / `BAD_RESPONSE` / `HTTP_<状态码>` / `EXCEPTION`，或服务商自己的码（如腾讯 `CaptchaCode`、阿里云 `VerifyCode`）。

### 2.1 统一登录验证门户（图形验证码 / 动态口令 / 第三方）

登录相关的三类验证都从 `Verifications` 走，spring 侧只保留一个薄适配：

```java
// 图形验证码：服务端签发 key，客户端回传 key + 用户输入
CaptchaVerifyResult r1 = Verifications.verify("graphical",
        VerificationRequest.graphical(key, userInput), VerificationConfig.of(store));

// 动态口令（TOTP，Base32 密钥来自用户资料）
CaptchaVerifyResult r2 = Verifications.verify("totp",
        VerificationRequest.totp(secret, code), VerificationConfig.of(Map.of(), null));

// 第三方人机验证（token 为前端 widget 的一次性凭证）
CaptchaVerifyResult r3 = Verifications.verify("turnstile",
        VerificationRequest.thirdParty(token, ip), VerificationConfig.of(Map.of("secretKey", secret), null));
```

- 类型列表：`Verifications.types()`（含 `GRAPHICAL`、`TOTP` 与四家服务商）。
- 图形验证码答案存放：`CaptchaCodeStore`（`save/get/remove`）；默认 `MemoryCaptchaCodeStore`，多实例由宿主提供共享实现。
- 一次性语义：图形验证码校验**通过后**删除答案（输错保留，便于重试）；答案在 `TTL` 后过期。

---

## 3. 各服务商凭证格式与配置键

| provider | 前端 token（一次性凭证） | 必需配置键 | 可选键 |
| --- | --- | --- | --- |
| `aliyun` | `captchaVerifyParam` 原文（阿里云返回的 JSON 串） | `accessKeyId`、`accessKeySecret` | `sceneId`、`endpoint` |
| `geetest` | JSON：`{lot_number, captcha_output, pass_token, gen_time}` | `captchaKey`（极验私钥） | `endpoint` |
| `tencent` | JSON：`{ticket, randstr}` | `secretId`、`secretKey`、`captchaAppId`（数字）、`appSecretKey` | `region`、`endpoint` |
| `turnstile` | token 原文 | `secretKey` | `endpoint` |

公共可选键：`connectTimeout`（默认 5000）、`readTimeout`（默认 8000）、`proxyHost`、`proxyPort`（境内访问 Turnstile 等境外服务时用）。

`endpoint` 用于私有化部署、代理转发与自动化测试替换服务商地址，不写时走官方地址。

---

## 4. 快速开始

```java
import com.chua.captcha.verify.CaptchaVerifiers;
import com.chua.captcha.verify.CaptchaVerifyConfig;
import com.chua.captcha.verify.CaptchaVerifyRequest;
import com.chua.captcha.verify.CaptchaVerifyResult;

CaptchaVerifyConfig config = CaptchaVerifyConfig.of(Map.of(
        "secretKey", System.getenv("TURNSTILE_SECRET")));

CaptchaVerifyResult result = CaptchaVerifiers.verify(
        "turnstile", new CaptchaVerifyRequest(token, clientIp), config);

if (!result.success()) {
    // result.message() 可直接展示给用户；result.code() 用于日志与排障
}
```

---

## 5. SPI 扩展点

接口 `com.chua.captcha.verify.CaptchaVerifier`，索引 `META-INF/extensions/com.chua.captcha.verify.CaptchaVerifier`：

```text
aliyun=com.chua.captcha.verify.support.AliyunCaptchaVerifier
geetest=com.chua.captcha.verify.support.GeetestCaptchaVerifier
tencent=com.chua.captcha.verify.support.TencentCaptchaVerifier
turnstile=com.chua.captcha.verify.support.TurnstileCaptchaVerifier
```

新增服务商：实现 `CaptchaVerifier`（无状态、无参构造），标 `@Spi("别名")`，并登记索引。

---

## 6. 构建与测试

```bash
mvn -o -pl utils-support-algorithm-parent/utils-support-captcha-verify-starter compile
mvn -o -pl utils-support-algorithm-parent/utils-support-captcha-verify-starter test \
  "-Dmaven.test.skip=false" "-DskipTests=false"
```

门户测试 `CaptchaVerifiersTest` 用本机 HTTP 桩替换四家服务商接口，校验参数、签名与结果判定（15 项）。

---

## 7. 边界：这些能力不在本模块

- 登录页 widget、脚本加载、登录/发信前置拦截 → 前端 `ReThirdPartyCaptcha.vue` 与 `spring-support-common-starter`、`spring-api-support-common-system-starter`。
- 验证码出题与图形校验 → `spring-support-common-starter`（`/v1/captcha`）。
- 打码平台（解别人的验证码）→ `utils-support-captcha-starter`。
