# utils-support-alibaba-starter

阿里云官方 SDK 的 SPI 实现集合：通义千问对话、通义万相生图、OSS 对象存储、短信、语音电话、支付宝支付，以及 ACME/CAS 数字证书。业务代码从公共契约进入，不直接依赖实现类。

## 安装

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-alibaba-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

## 统一 SPI 入口

| 公共契约 | SPI 名 | 本模块实现 | 前置条件 |
| --- | --- | --- | --- |
| `ChatClient` | `alibaba` | `AlibabaChatClient` | DashScope API Key |
| `ImageClient` | `alibaba` | `AlibabaImageClient` | DashScope API Key |
| `FileStorage` | `oss` | `AliYunFileStorage` | OSS AccessKey/Secret、Bucket、Endpoint |
| `MessagePush` | `alibaba-sms` | `AlibabaSmsMessagePush` | `sms.accessKey` / `sms.secretKey` / `sms.signName` / `sms.templateCode` |
| `VoiceCall` | `alibaba-voice` | `AlibabaVoiceCall` | 阿里云语音服务参数 |
| `PaymentChannel` | `alipay` | `AlipayProvider` | `AlipayConfig`（AppId、应用私钥、支付宝公钥等） |
| `AcmeProvider` | `cas` | `AlibabaCasProvider` | CAS SDK（provided，见下文） |

先枚举当前 classpath 的实现，再按名称创建：

```java
import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.image.ImageClient;
import com.chua.common.support.spi.ServiceProvider;

System.out.println(ServiceProvider.of(ChatClient.class).getExtensions());  // 包含 alibaba
System.out.println(ServiceProvider.of(ImageClient.class).getExtensions()); // 包含 alibaba
```

### 对话与生图

```java
import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.ChatClientSetting;
import com.chua.common.support.ai.image.ImageClient;
import com.chua.common.support.ai.image.ImageClientSetting;
import java.awt.image.BufferedImage;

try (ChatClient chat = ChatClient.create(ChatClientSetting.builder()
        .provider("alibaba")
        .appKey(System.getenv("DASHSCOPE_API_KEY"))
        .model("qwen-plus")
        .build())) {
    System.out.println(chat.system("你是简洁的中文助手").chatSync("你好"));
}

try (ImageClient image = ImageClient.create(ImageClientSetting.builder()
        .provider("alibaba")
        .appKey(System.getenv("DASHSCOPE_API_KEY"))
        .model("wanx-v1")
        .build())) {
    BufferedImage png = image.size(1024, 1024).generate("水墨风格的山谷，留白构图");
}
```

`ChatClient.create(provider, apiKey)` 只传 API Key；需要 `baseUrl`、代理、默认模型时用 `ChatClientSetting`。`ImageClient.create(provider, apiKey)` 同理，宽高由 `size(width, height)` 指定。

### OSS 对象存储

```java
import com.chua.common.support.storage.FileStorage;
import com.chua.common.support.storage.setting.BucketSetting;

BucketSetting bucket = BucketSetting.builder()
        .bucket(System.getenv("OSS_BUCKET"))
        .endpoint("https://oss-cn-hangzhou.aliyuncs.com")
        .accessKeyId(System.getenv("ALIYUN_ACCESS_KEY_ID"))
        .accessKeySecret(System.getenv("ALIYUN_ACCESS_KEY_SECRET"))
        .build();

try (FileStorage storage = FileStorage.createStorage("oss", bucket)) {
    // storage.putObject(PutObjectRequest.builder()...build());
}
```

`endpoint` 必须是 OSS 服务地址；不同地域的 endpoint 不能混用。`FileStorage` 的失败通过 `ResultCode.FAILURE` 返回，不抛异常，调用方需要检查结果码。

### 短信与语音

短信与语音使用 `MessageEnvironment` 传凭据；SPI 实例由公共门面按名称新建：

```java
import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.task.message.MessageEnvironment;
import com.chua.common.support.task.message.MessagePush;
import com.chua.common.support.network.voice.VoiceCall;

MessageEnvironment smsEnv = new MessageEnvironment()
        .set("sms.accessKey", System.getenv("ALIYUN_ACCESS_KEY_ID"))
        .set("sms.secretKey", System.getenv("ALIYUN_ACCESS_KEY_SECRET"))
        .set("sms.signName", System.getenv("ALIYUN_SMS_SIGN"))
        .set("sms.templateCode", System.getenv("ALIYUN_SMS_TEMPLATE"));
MessagePush sms = ServiceProvider.of(MessagePush.class)
        .getNewExtension("alibaba-sms", smsEnv);

MessageEnvironment voiceEnv = new MessageEnvironment()
        .set("voice.accessKey", System.getenv("ALIYUN_ACCESS_KEY_ID"))
        .set("voice.secretKey", System.getenv("ALIYUN_ACCESS_KEY_SECRET"))
        .set("voice.ttsCode", System.getenv("ALIYUN_VOICE_TTS_CODE"))
        .set("voice.calledShowNumber", System.getenv("ALIYUN_VOICE_SHOW_NUMBER"));
VoiceCall voice = ServiceProvider.of(VoiceCall.class)
        .getNewExtension("alibaba-voice", voiceEnv);
```

`MessagePush.send(MessageRequest)`、`VoiceCall.call(CallRequest)` 的具体参数以契约与阿里云控制台配置为准；未开通短信/语音服务时，SDK 会返回对应业务错误。

### 支付宝

`PaymentChannel` 的 `getChannel("alipay")` 只能拿到无参实例，无法携带商户配置；实际支付使用 `AlipayProvider(AlipayConfig)`：

```java
import com.chua.alibaba.support.payment.AlipayConfig;
import com.chua.alibaba.support.payment.AlipayProvider;
import com.chua.payment.spi.PaymentChannel;

PaymentChannel alipay = new AlipayProvider(AlipayConfig.builder()
        .appId(System.getenv("ALIPAY_APP_ID"))
        .privateKey(System.getenv("ALIPAY_PRIVATE_KEY"))
        .alipayPublicKey(System.getenv("ALIPAY_PUBLIC_KEY"))
        .notifyUrl(System.getenv("ALIPAY_NOTIFY_URL"))
        .build());
```

本实现只覆写 `pay()`；退款、查单、关单等能力未实现，调用会落到契约默认的 `UnsupportedOperationException`。

---

## CAS 数字证书

阿里云 **数字证书管理服务（CAS）**（原 SSL 证书服务）的 AcmeProvider SPI 实现，作为 `utils-support-acme-starter`（基于 ACME4J 连接 Let's Encrypt）之外的第二个 `AcmeProvider` 实现，让现有 SSL 证书自动化申请业务可一键切换到阿里云账号体系。

| 项 | 值 |
|----|----|
| OpenAPI 版本 | `2020-04-07` |
| Java SDK | `com.aliyun:cas20200407:3.6.0`（**provided 范围**） |
| SDK 风格 | Tea OpenAPI（`tea-openapi`、`tea-util`、`tea`、`endpoint-util`、`openapiutil`，同样 **provided**） |
| 业务接口 | `com.chua.common.support.network.ssl.AcmeProvider` |

### provided 依赖说明

CAS SDK（332 KB）+ Tea 运行时（合计约 100 KB）属于阿里云 OpenAPI 体系产物，本身已 shading 了 okhttp/okio/openssl/gson/bouncycastle 等三方库。**provided** 模式下本模块发布 jar 不包含这些 SDK，用户（业务集成方）需在运行期自行提供：

```xml
<dependency>
    <groupId>com.aliyun</groupId>
    <artifactId>cas20200407</artifactId>
    <version>3.6.0</version>
</dependency>
<dependency>
    <groupId>com.aliyun</groupId>
    <artifactId>tea-openapi</artifactId>
    <version>0.3.12</version>
</dependency>
<dependency>
    <groupId>com.aliyun</groupId>
    <artifactId>tea-util</artifactId>
    <version>0.2.26</version>
</dependency>
<dependency>
    <groupId>com.aliyun</groupId>
    <artifactId>tea</artifactId>
    <version>1.4.1</version>
</dependency>
<dependency>
    <groupId>com.aliyun</groupId>
    <artifactId>endpoint-util</artifactId>
    <version>0.0.8</version>
</dependency>
<dependency>
    <groupId>com.aliyun</groupId>
    <artifactId>openapiutil</artifactId>
    <version>0.2.2</version>
</dependency>
```

### SPI 参数映射

`AcmeProvider.connect(serverUrl, email, privateKeyPem, eabKid, eabHmacKey)` 在 CAS 实现中等价于：

| SPI 参数 | CAS 等价 | 示例 |
|----------|---------|------|
| `serverUrl` | RegionId | `cn-hangzhou` |
| `email` | 联系人邮箱 | `admin@example.com` |
| `privateKeyPem` | AccessKeyId | `LTAI5txxxxxxxxxxxx` |
| `eabKid` | AccessKeySecret | `Kxxxxxxxxxxxxxxxxxxx` |
| `eabHmacKey` | productCode（证书产品编码） | `digicert-free-1-free`（默认） |

### AcmeProvider 方法实现

| SPI 方法 | CAS 实现要点 |
|---------|-------------|
| `connect` | 构造 `com.aliyun.teaopenapi.models.Config`（setAccessKeyId/setAccessKeySecret/setType("access_key")/setRegionId/setEndpoint），新建 `com.aliyun.cas20200407.Client` |
| `getValidationInfo(domains, challengeType)` | 内部走 `createCertificateForPackageRequest` 下单 + `describeCertificateState` 拉验证记录。仅取 `domains[0]` 作为下单主域名。 |
| `requestCertificate(domains, challengeType)` | 若 `challengeType` 是 PEM（含 `-----BEGIN CERTIFICATE REQUEST-----`）则视为 CSR 传入；调用 `applyCertificate(instanceId)` 触发签发；轮询 `describeCertificateState` + `getCertificateDetail` 拿证书详情。 |
| `renewCertificate(domains, challengeType)` | 必须传 CSR PEM；走 `renewCertificateOrderForPackageRequest(orderId, csr)` 续签。 |
| `revokeCertificate(certificatePem)` | CAS 需要 `certificateId` + `instanceId`，SPI 签名仅有 PEM 不够，**固定返回 false**，请改用扩展方法 `revokeCertificateWithId(Long, String)`。 |
| `getAccountPrivateKeyPem` | 阿里云账号体系无 EAB 私钥，**固定返回 null**。 |
| `close` | 清空缓存 + 置空 client。 |

### 证书状态机（CAS）

```
CreateCertificateForPackageRequest → orderId
        │
        ▼
DescribeCertificateState(orderId)
        │  返回 recordDomain/recordType/recordValue（DNS）或 uri/content（HTTP）
        ▼
  用户部署验证记录
        │
        ▼
ApplyCertificate(instanceId)        ← 触发签发
        │
        ▼
DescribeCertificateState(orderId)  ← 轮询等 certId
        │
        ▼
GetCertificateDetail(certificateId) ← 拿证书链 + certIdentifier(PEM) + notBefore/notAfter
```

### 关于免费证书

阿里云 CAS 提供 **Digicert DV 单域名证书** 免费体验（默认 3 个月有效期，可按账号额度申领多张），productCode 为 `digicert-free-1-free`。免费证书可走完整流程（申请 → DNS 验证 → 签发 → 下载）。其他品牌（GlobalSign、Wosign、CFCA、Entrust）均为付费套餐，需先在阿里云控制台购买实例（`InstanceId`），下单时通过 `productCode` 指定。

### 已知限制

- SPI 的 `revokeCertificate(certificatePem)` 与 CAS 的"certificateId + instanceId"接口不直接对应；本实现扩展提供 `revokeCertificateWithId(Long, String)`，业务层需自行维护 cert PEM → ID 映射（或扩展 `AcmeProvider` 接口）。
- 多域名场景（`domains` 含多个）：CAS `CreateCertificateForPackageRequest.domain` 字段只支持单域名；如需 SAN，应将多个域名放入 CSR 的 SAN 字段，本实现已将 `domains[0]` 作为主域名，其余作 CSR SAN（业务层生成 CSR 时实现）。
- 验证记录 `DescribeCertificateState` 是**同步查询**接口；用户部署验证记录后需重新调用 `applyCertificate` 才能触发签发。

---

## 配置说明

本模块没有 Spring 配置绑定，也没有 `application.yml` 属性前缀；AccessKey/SecretKey、地域、Bucket、模板等参数通过各自的 `Setting` 对象或构造参数传入。引入依赖只代表 SPI 实现可用，调用云服务仍需有效凭据与已开通的产品权限。

---

## 依赖关系

```
utils-support-alibaba-starter
├── utils-support-common-starter
├── utils-support-network-starter
├── utils-support-payment-starter
├── utils-support-auth-starter
```