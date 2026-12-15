# utils-support-pay-starter

支付通道 SPI 契约：`PaymentChannel`、门户 `PaymentChannels`、请求/结果 record 与钱包形状实现。本模块不含任何渠道实现、商户实体或订单业务。

## 安装

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-pay-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

直接依赖 `utils-support-common-starter`（`ServiceProvider` 门户与 `@Spi` 注解来源）；不依赖 Spring、数据库驱动或 HTTP 客户端。

## 契约

`com.chua.payment.spi.PaymentChannel`：

| 方法 | 语义 | 默认实现 |
| --- | --- | --- |
| `supports(String channelType, String channelSubType)` | 是否支持该渠道类型/子类型 | 必须实现 |
| `createOrder(PaymentChannelConfig, OrderCreateRequest)` | 预下单 | 返回 `success=true` 与 `orderNo`，不落库 |
| `qrcode(PaymentChannelConfig, PaymentRequest)` | 为待支付订单生成扫码内容 | 抛 `UnsupportedOperationException("该通道不支持扫码支付")` |
| `pay(PaymentChannelConfig, PaymentRequest)` | 发起支付 | 必须实现 |
| `query(PaymentChannelConfig, String orderNo)` | 查询支付结果 | 必须实现 |
| `close(PaymentChannelConfig, String orderNo)` | 关闭订单 | 返回 `false` |
| `refund(PaymentChannelConfig, RefundRequest)` | 申请退款 | 必须实现 |
| `queryRefund(PaymentChannelConfig, RefundRequest)` | 查询退款 | 必须实现 |

六个 IJPay 实现都**没有**覆写 `createOrder` 与 `qrcode`：第三方扫码地址由 `pay()` 的 `payUrl` 返回（微信 `code_url`、银联 `code_url/pay_url/qr_code`、京东 `payUrl/qrCode`），`qrcode()` 只由钱包实现提供。

## 配置载体

`PaymentChannelConfig` 是 record，字段与 spring 商户渠道台账一一对应：

| 字段 | 说明 |
| --- | --- |
| `channelId` / `merchantId` | 渠道与商户标识（台账主键，可空） |
| `channelType` / `channelSubType` | `WECHAT`、`ALIPAY`、`UNIONPAY`、`JDPAY`、`PAYPAL`、`QQ`、`WALLET` 与 `NATIVE`/`JSAPI`/`H5`/`APP` 等 |
| `appId` / `merchantNo` | 应用 ID 与商户号 |
| `apiKey` / `privateKey` / `publicKey` / `certPath` | 已解密凭据；PEM 文本或证书路径 |
| `sandboxMode` | `1` = 沙箱，`sandbox()` 直接判定 |
| `notifyUrl` / `returnUrl` | 异步通知与同步跳转 |
| `extConfig` | 渠道私有项，`ext(key, fallback)` 取文本（空串回落缺省） |

密钥在此为明文，由调用方负责保管与脱敏展示。

## 请求与结果

- `request.PaymentRequest`：`orderNo/userId/amount/subject/body/notifyUrl/returnUrl/currency/expireTime/payerOpenId/clientIp/deviceId/userAgent/attach`。
- `request.OrderCreateRequest`、`request.RefundRequest`（含 `tradeNo`、`refundNo`、`refundAmount`、`totalAmount`）。
- `result.PaymentResult`：`success/tradeNo/message/payUrl/launchType/formHtml/body/sdkParams/paidAmount/status/rawResponse`，另保留 9 参兼容构造。
- `result.RefundResult`、`result.OrderCreateResult`、`QrCodeResult(orderNo/codeUrl/channel/expireAt)`。

## 门户

```java
import com.chua.payment.spi.PaymentChannel;
import com.chua.payment.spi.PaymentChannels;

// 1) 按别名取实现（未注册抛 IllegalStateException，列出已注册别名）
PaymentChannel wechat = PaymentChannels.get("wx");

// 2) 按渠道类型/子类型取实现：先按类型别名，未命中再遍历全部实现
PaymentChannel channel = PaymentChannels.channelOf("WECHAT", "NATIVE");

// 3) 只判能力
boolean ok = PaymentChannels.supports("ALIPAY", "WEB");

// 4) 已注册别名（大写）
Set<String> names = PaymentChannels.extensions();
```

`get(name)` 会先 `trim().toLowerCase()`，而 `ServiceProvider#getExtension` 本身大小写不敏感；`extensions()` 返回大写别名，断言时不要用小写比对。

## 钱包形状实现

`impl.WalletPaymentChannel`（`@Spi("wallet")`）：

- `supports` 只认 `WALLET` + `BALANCE`。
- `qrcode` 生成 `<extConfig.qrBaseUrl>/qrcode/wallet/confirm?orderNo=<orderNo>`，过期时间取 `request.expireTime()`，缺省 `now + 15 分钟`。
- `pay/query/refund/queryRefund` 一律返回 `success=false` 并说明「需由 spring 钱包业务执行」，**不伪造到账**。

真实余额冻结、扣款与退款入账仍由 spring 钱包业务完成。

## 扩展示例

新增渠道只需实现接口并在本模块类路径下注册索引：

```java
@Spi({"mychannel"})
public class MyChannel implements PaymentChannel { /* ... */ }
```

```
src/main/resources/META-INF/extensions/com.chua.payment.spi.PaymentChannel
mychannel=com.example.MyChannel
```

只加 `@Spi` 不加索引时，`PaymentChannels.get("mychannel")` 在运行期找不到实现。

## 边界

- 不含商户台账、订单表、状态机、回调验签与对账（属 `spring-api-support-common-payment-starter`）。
- 不含真实资金验证；各渠道「协议已实现」不等于生产凭据已实测。
- 不含前端支付页（属各前端应用）。

## 构建

```bash
mvn -o -pl utils-support-pay-parent/utils-support-pay-starter -am compile -DskipTests
```

返回 [支付分组](../README.md) 或 [完整目录](../../README.md)。
