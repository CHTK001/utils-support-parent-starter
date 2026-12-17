# utils-support-sms-starter

> utils 体系的**短信推送模块**：作为 `MessagePush` SPI 的 `sms` 提供者，用 [sms4j](https://gitee.com/dromara/sms4j) 统一对接阿里云、腾讯云、百度云、华为云等短信服务商；不再按厂商各写一份 `MessagePush`。
>
> 版本：`4.0.0.51`｜JDK：`25`｜包名：`com.chua.sms.support`

---

## 目录

- [1. 模块定位](#1-模块定位)
- [2. 核心 API](#2-核心-api)
- [3. 快速开始](#3-快速开始)
- [4. 配置项](#4-配置项)
- [5. 支持的服务商](#5-支持的服务商)
- [6. SPI 扩展点](#6-spi-扩展点)
- [7. 构建与依赖](#7-构建与依赖)
- [8. 边界](#8-边界)

---

## 1. 模块定位

### 1.1 Maven 坐标

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-sms-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

### 1.2 它是什么 / 不是什么

| 维度 | 是 | 不是 |
| --- | --- | --- |
| 定位 | `MessagePush` SPI 的 `sms` 实现，把发送请求交给 sms4j 的厂商实现 | 不是某个运营商的专用 SDK |
| 厂商 | 阿里云 / 腾讯云 / 百度云 / 华为云 / 云片 / 容联 / 亿美 … 由 `sms.supplier` 选择（见第 5 节） | 不改变厂商协议，不自研签名与报文 |
| 形态 | 单实现类 `SmsMessagePush` + 两行 SPI 登记，无 Spring 依赖 | 不是 Spring Boot starter，无自动配置、无 yml 属性绑定 |
| 依赖 | 只依赖 `utils-support-common-starter` 与 `org.dromara.sms4j:sms4j-core` | 不依赖任何云厂商 SDK（由 sms4j 内置 HTTP 实现） |

**判断口径**：需要发短信就用本模块；需要邮件、站内信、Webhook 时用对应的 `MessagePush` 实现。

### 1.3 规模

- Java 源文件 **1** 个：`com.chua.sms.support.SmsMessagePush`。
- SPI 登记文件 **1** 个：`src/main/resources/META-INF/extensions/com.chua.common.support.task.message.MessagePush`（登记 `sms`）。

---

## 2. 核心 API

| 成员 | 说明 |
| --- | --- |
| `SmsMessagePush()` | 默认构造，使用空的 `MessageEnvironment`（`MessagePush.create("sms")` 走这条路径） |
| `SmsMessagePush(MessageEnvironment environment)` | 指定环境配置，所有短信参数从这里读取 |
| `String getProvider()` | 返回 `"sms"` |
| `MessageResponse send(MessageRequest request)` | 发送短信；厂商异常原样抛出（`MessagePush#send` 声明 `throws Exception`） |
| `List<TemplateInfo> listTemplates()` | 已登记模板（sms4j 不提供模板枚举，默认空） |
| `TemplateInfo getTemplate(String templateId)` | 按标识取模板，未登记返回 `null` |

发送语义（两种方式，都支持占位符）：

| 方式 | 触发条件 | 占位符处理 |
| --- | --- | --- |
| 模板 ID | 请求带 `templateId`，或未带而环境配置了 `sms.templateCode` | 参数值里的 `${var}` / `{{var}}` 先按同一参数表展开，再交给运营商模板 |
| 自有内容 | 无模板且带 `content`；或用 `extra.sms.mode=content` 强制 | `content` 里的 `${var}` / `{{var}}` 用 `templateParams` 渲染后作为短信原文下发 |

- 两种都支持 `${key}` 与 `{{key}}` 两种写法；缺失变量保留原占位符（不静默清空）。
- 显式 `extra.sms.mode=template` 时即使带 `content` 也走模板；缺模板会抛可读错误。
- 两者都没有 → 抛 `IllegalArgumentException`（提示同时给出 `templateId` 与 `content` 两条路）。
- 自有内容是否被厂商接受取决于其产品能力（部分运营商只能发审核模板），本层只做原样下发。

结果映射：`SmsResponse#isSuccess()` 透出为 `MessageResponse#isSuccess()`；`messageId` 从厂商原返回体里按常见键（`bizId` / `serialNo` / `requestId` 等）提取，取不到为 `null`；失败时 `errorMessage` 取原返回体的 `message` / `msg` 等字段，取不到则是原文。

### 2.2 通道缓存

`MessageEnvironment` 的内容指纹不变时复用已创建的 `SmsBlend`；指纹变化（如账号切换）时重建。

> 本实现**不经过** `SmsFactory#createSmsBlend`：那会把实例注册进进程级 `BLENDS` 与负载均衡表，而 `MessagePush` 是按发送调用创建的短生命周期对象，逐次注册会无界累积。这里直接经 `ProviderFactoryHolder` 取厂商工厂创建。

---

## 3. 快速开始

```java
import com.chua.common.support.task.message.MessageEnvironment;
import com.chua.common.support.task.message.MessagePush;
import com.chua.common.support.task.message.MessageRequest;
import com.chua.common.support.task.message.MessageResponse;
import com.chua.sms.support.SmsMessagePush;

import java.util.Map;

public class SmsDemo {

    public static void main(String[] args) throws Exception {
        MessageEnvironment environment = new MessageEnvironment()
                .set("sms.supplier", "alibaba")
                .set("sms.accessKey", "***")
                .set("sms.secretKey", "***")
                .set("sms.signName", "你的签名")
                .set("sms.templateCode", "SMS_123456");

        MessagePush push = new SmsMessagePush(environment);

        MessageResponse resp = push.send(MessageRequest.builder()
                .to("13800000000")
                .templateId("SMS_123456")
                .templateParams(Map.of("code", "1234"))
                .build());

        System.out.println(resp.isSuccess() + " / " + resp.getMessageId() + " / " + resp.getDurationMillis() + "ms");
    }
}
```

自有内容（不填模板，占位符由参数渲染）：

```java
MessageResponse free = push.send(MessageRequest.builder()
        .to("13800000000")
        .content("你好 ${name}，本次验证码 {{code}}，5 分钟内有效")
        .templateParams(Map.of("name", "张三", "code", "1234"))
        .extra(Map.of("sms.mode", "content"))   // 可省略；省略时 content 优先于环境默认模板
        .build());
```

说明：

- `MessageRequest.builder().build()` 要求 `to` 非空，否则抛 `IllegalArgumentException`。
- 需要可携带配置的实例时用 `new SmsMessagePush(environment)`，或
  `ServiceProvider.of(MessagePush.class).getNewExtension("sms", environment)`；
  `MessagePush.create("sms")` 走无参构造，环境为空，发送时会因缺少服务商凭据失败。

---

## 4. 配置项

全部配置经 `MessageEnvironment` 传入，键前缀 `sms.`（也接受 `sms4j.`）：

| 键 | 必填 | 说明 |
| --- | --- | --- |
| `sms.supplier` | 否 | 服务商标识，缺省 `alibaba`；也接受 `aliyun` / `阿里云` / `tencent` / `腾讯` / `baidu` / `huawei` 等写法 |
| `sms.accessKey` | 是 | 账号 AccessKeyId（腾讯云即 SecretId）；兼容 `sms.accessKeyId` / `sms.secretId` |
| `sms.secretKey` | 是 | 账号 AccessKeySecret；兼容 `sms.accessKeySecret` |
| `sms.signName` | 视厂商 | 短信签名；兼容 `sms.signature` |
| `sms.templateCode` | 否 | 默认模板编码；请求 `templateId` 优先 |
| `sms.appId` | 视厂商 | 短信应用 ID（腾讯云 / 华为云等的 SdkAppId）；兼容 `sms.sdkAppId` |
| `sms.regionId` | 否 | 地域；厂商配置无 `regionId` 时写入 `territory` |
| `sms.&lt;属性&gt;` | 否 | 其它厂商参数按 camelCase（或中划线）直写厂商配置对象，如 `sms.requestUrl` / `sms.sender` / `sms.connTimeout` |

空字符串视为「未配置」，不会覆盖厂商配置对象的默认值。

---

## 5. 支持的服务商

`sms4j-provider` 自带的以下实现已在本模块启动时注册（`sms.supplier` 取括号内的值）：

| 服务商 | supplier | 服务商 | supplier |
| --- | --- | --- | --- |
| 阿里云 | `alibaba` | 腾讯云 | `tencent` |
| 百度云 | `baidu` | 华为云 | `huawei` |
| 云片 | `yunpian` | 容联云 | `cloopen` |
| 天翼云 | `ctyun` | 亿美软通 | `emay` |
| 网易云信 | `netease` | 合一 | `unisms` |
| 助通 | `zhutong` | 联麓 | `lianlu` |
| 鼎众 | `dingzhong` | 七牛云 | `qiniu` |
| 创蓝 | `chuanglan` | 极光 | `jiguang` |
| 布丁云 V2 | `buding_v2` | 中国移动云 MAS | `mas` |
| 螺丝帽 | `luosimao` | SUBMAIL | `mysubmail` |
| 旦米 | `danmi` | 联通一信通 | `yixintong` |
| 梦网 | `montnets` | 互亿无线 | `huyi` |

京东云（`jdcloud`）需要额外的 `com.jdcloud.sdk:sms`，未随本模块注册；接入时请自行补充该 SDK 并注册 `JdCloudFactory`。

各厂商的必填字段不同（例如腾讯云需要 `sms.appId`），以 sms4j 对应 `*Config` 的字段为准。

---

## 6. SPI 扩展点

本模块**不定义新的 SPI 接口**，它是 `utils-support-common-starter` 中 `MessagePush` SPI 的一个实现方：

| 项 | 值 |
| --- | --- |
| SPI 接口 | `com.chua.common.support.task.message.MessagePush` |
| 提供者名 | `sms`（`@Spi("sms")`，`getProvider()` 返回 `sms`） |
| 实现 | `com.chua.sms.support.SmsMessagePush` |
| 登记文件 | `src/main/resources/META-INF/extensions/com.chua.common.support.task.message.MessagePush`，内容一行：`sms=…` |

```java
import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.task.message.MessagePush;

MessagePush push = ServiceProvider.of(MessagePush.class).getNewExtension("sms", environment);
```

---

## 7. 构建与依赖

```bash
mvn -pl utils-support-cloud-parent/utils-support-sms-starter -am clean package
```

| 依赖 | 用途 | 范围 |
| --- | --- | --- |
| `com.chua:utils-support-common-starter` | `MessagePush` 契约、`MessageEnvironment` / `MessageRequest` / `MessageResponse` / `TemplateInfo`、SPI 与反射工具 | compile |
| `org.dromara.sms4j:sms4j-core` | 短信门面（聚合 `sms4j-provider` / `api` / `comm` 与全部厂商实现），纯 Java | compile |
| `org.projectlombok:lombok` | 父 POM 继承的编译期注解处理 | provided |

`sms4j` 传递引入 `hutool-json` / `hutool-http` / `hutool-crypto`，版本由根 POM 统一到 `5.8.48`。

---

## 8. 边界

| 能力 | 去处 |
| --- | --- |
| `MessagePush` 接口本身、SPI 发现 | `utils-support-common-starter` |
| 邮件、钉钉/飞书/微信等其它通道 | `utils-support-email-starter`、`utils-support-dingding-starter` 等（Webhook 推送实现在 `utils-support-common-starter`） |
| 运营商模板的增删改查 | 各厂商控制台；sms4j 只做下发，没有模板枚举接口，`listTemplates()` 恒为已登记项 |
| 通道状态回执 / 上行短信 | 源码未提供；需要时由厂商控制台或回调网关处理 |
| Spring Boot 自动配置、yml 属性绑定 | 源码未提供；本模块不是 Spring starter，配置经 `MessageEnvironment` 传入 |
