# utils-support-pay-alipay-starter

支付宝 IJPay 实现：电脑网站、手机网站、APP 与当面付扫码。SPI 别名 `ali` / `alipay`。

## 安装

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-pay-alipay-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

依赖 `utils-support-pay-starter` 与 `com.github.javen205:IJPay-AliPay`（版本由父 POM 统一 `3.0.0`）。

## 通道识别

- `channelType = ALIPAY`；
- `channelSubType` 为 null 或 `WEB`、`WAP`、`APP`、`FACE_TO_FACE`、`SANDBOX`。

## 使用

```java
PaymentChannel channel = PaymentChannels.get("ali");
PaymentResult result = channel.pay(config, request);
```

`pay()` 按子类型分派：

| 子类型 | 接口 | 返回 |
| --- | --- | --- |
| `WAP` | `AliPayApi.wapPayStr` | `formHtml` + `payUrl`（表单 HTML），`launchType=WAP` |
| `APP`、`SANDBOX_APP` | `AliPayApi.appPayToResponse` | `body`（调起串），`launchType=APP` |
| `FACE_TO_FACE` | `AliPayApi.tradePrecreatePayToResponse` | `payUrl` 为 `qr_code`，`launchType=FACE_TO_FACE` |
| 其它（缺省/`WEB`/`SANDBOX`） | `AliPayApi.tradePage` | `formHtml` + `payUrl`（表单 HTML），`launchType=WEB` |

子类型 `SANDBOX` 不在前三个分支内，因此走网页支付；网关地址由 `sandboxMode` 决定，不由子类型决定。

## 凭据与配置

| 项 | 来源 | 说明 |
| --- | --- | --- |
| `appId` | 必填 | 支付宝应用 ID |
| `privateKey` | 必填 | 应用私钥（PEM 文本） |
| `publicKey` | 必填 | **支付宝公钥**（不是应用公钥） |
| `extConfig.charset` | 缺省 `UTF-8` | 字符集 |
| `extConfig.signType` | 缺省 `RSA2` | 签名类型 |
| `extConfig.serverUrl` | 可空 | 显式网关，非空时优先 |
| `sandboxMode = 1` | 沙箱 | 网关 `https://openapi-sandbox.dl.alipaydev.com/gateway.do`（旧域名 `openapi.alipaydev.com` 证书已过期，别再用） |
| 其它 | 生产 | 网关 `https://openapi.alipay.com/gateway.do` |

IJPay 支付宝是静态 API + ThreadLocal 配置：每次调用先 `AliPayApiConfigKit.setThreadLocalAliPayApiConfig(config)`，`finally` 中移除，避免串号。

金额按元、保留两位小数的字符串传递。

## 已实现

| 方法 | 行为 |
| --- | --- |
| `pay` | WEB/WAP/APP/当面付四类下单 |
| `query` | `tradeQueryToResponse`，`isSuccess` 判成功并回填 `trade_status` |
| `close` | `tradeCloseToResponse`，`isSuccess` 返回 |
| `refund` | `tradeRefundToResponse`，需 `refundNo`，成功返回 `SUCCESS` |
| `queryRefund` | `tradeRefundQueryToResponse`，需 `refundNo` |

未覆写 `createOrder`、`qrcode`：扫码走 `pay()` 的 `payUrl`。

## 边界与未实测

- 不含回调验签、订单状态机与对账（属 spring 支付业务）。
- 未实现支付宝 v3 接口族（当前走 v2 网关 + RSA2）。
- 真实资金未验证：需要真实应用私钥、支付宝公钥与可回调地址后小额实测。

## 构建

```bash
mvn -o -pl utils-support-pay-parent/utils-support-pay-alipay-starter -am compile -DskipTests
```

返回 [支付分组](../README.md)。
