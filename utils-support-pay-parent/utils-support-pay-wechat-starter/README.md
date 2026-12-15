# utils-support-pay-wechat-starter

微信支付 IJPay 实现：API v3 为主、v2 兼容。SPI 别名 `wx` / `wechat`。

## 安装

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-pay-wechat-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

依赖 `utils-support-pay-starter`（契约）与 `com.github.javen205:IJPay-WxPay`（版本由 `utils-support-pay-parent` 统一为 `3.0.0`）。

## 通道识别

`supports(channelType, channelSubType)`：

- `channelType` 为 `WECHAT` 或 `EPAY`；
- `channelSubType` **必须非空**，取值 `NATIVE`、`JSAPI`、`MINI_PROGRAM`、`H5`、`APP`、`CODE`。

`channelSubType` 为 null 时返回 `false`（与其它渠道不同，微信不会走缺省子类型）。

## 使用

```java
import com.chua.payment.spi.PaymentChannel;
import com.chua.payment.spi.PaymentChannels;
import com.chua.payment.spi.request.PaymentRequest;

PaymentChannel channel = PaymentChannels.get("wx");
PaymentResult result = channel.pay(config, new PaymentRequest(
        "ORDER-1", 1L, new BigDecimal("0.01"), "测试商品", null,
        "https://example.com/notify", null, "CNY", null,
        "openid-xxx", "127.0.0.1", null, null, "attach"));
```

`pay()` 返回 `PAYING`（成功受理）或 `FAILED`；`payUrl` 取渠道响应里的 `code_url`，缺失时回退 `prepay_id`。

## 协议选择

`extConfig.apiVersion = "v2"` 时走 v2，其余（含缺省）走 v3。

| 版本 | 必需凭据 | 用途 |
| --- | --- | --- |
| v3 | `appId`、`merchantNo`、`privateKey`（PEM 文本）、`extConfig.merchantSerialNo`（商户证书序列号）、`extConfig.platformSerialNo`、`certPath` 或 `extConfig.keyPath` | `WxPayV3Api` 的 native/jsapi/miniProgram/app/h5/code |
| v2 | `appId`、`merchantNo`、`apiKey`（商户 API 密钥）；退款另需 `certPath` 证书 | `WxPayApi` 统一下单/查单/关单/退款 |

`extConfig.domain` 非空时覆盖 API 域名。

## 子类型与下单接口

| 子类型 | v3 接口 | v2 `trade_type` |
| --- | --- | --- |
| `NATIVE`（缺省） | `nativePay` | `NATIVE` |
| `JSAPI` | `jsapiPay` | `JSAPI` |
| `MINI_PROGRAM` | `miniProgramPay` | `JSAPI` |
| `APP` | `appPay` | `APP` |
| `H5` | `h5Pay` | `MWEB` |
| `CODE` | `codePay` | `NATIVE` |

金额按分传递（`movePointRight(2)`），过期时间格式化 `yyyy-MM-dd'T'HH:mm:ssXXX`。

## 已实现

| 方法 | 行为 |
| --- | --- |
| `pay` | v3 或 v2 下单，返回 `PAYING` 与 `payUrl` |
| `query` | v3 `queryByOutTradeNo`；v2 `orderQuery`，`trade_state=SUCCESS` 判成功 |
| `close` | v3 2xx 即成功；v2 响应含 `return_code SUCCESS` 即成功 |
| `refund` | v3 `refund`；v2 `orderRefund`（需证书），受理返回 `PROCESSING` |
| `queryRefund` | v3 `refundQueryByOutRefundNo`；v2 `orderRefundQuery` |

`createOrder` 与 `qrcode` 未覆写，走契约默认（扫码地址经 `pay()` 的 `payUrl` 返回）。

## 边界与未实测

- v3 退款结果以渠道返回的 `status` 是否存在判定「已受理」，不解析业务终态；最终状态请用 `queryRefund` 复核。
- 回调验签、订单表与状态机不在本模块（属 spring 支付业务）。
- 真实资金未验证：需要商户号、APIv3 密钥/商户证书与可回调域名后小额实测。
- 直连商户模式以外的服务商/子商户参数未实现。

## 构建

```bash
mvn -o -pl utils-support-pay-parent/utils-support-pay-wechat-starter -am compile -DskipTests
```

返回 [支付分组](../README.md)。
