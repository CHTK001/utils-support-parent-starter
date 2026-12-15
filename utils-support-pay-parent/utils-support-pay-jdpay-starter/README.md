# utils-support-pay-jdpay-starter

京东支付 IJPay 实现：下单、查单、撤销（关单）与退款。SPI 别名 `jd` / `jdpay`。

## 安装

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-pay-jdpay-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

依赖 `utils-support-pay-starter` 与 `com.github.javen205:IJPay-JDPay`（版本由父 POM 统一 `3.0.0`）。

## 通道识别

- `channelType = JDPAY`；
- `channelSubType` 为 null 或 `WEB`、`H5`、`APP`、`JSAPI`。

## 凭据与配置

| 项 | 来源 | 说明 |
| --- | --- | --- |
| `merchantNo` | 必填 | 京东支付商户号 |
| `appId` | 必填 | 应用 ID |
| `privateKey` | 必填 | RSA 私钥 |
| `publicKey` | 必填 | 平台 RSA 公钥 |
| `apiKey` | 必填 | DES 密钥 |
| `extConfig.domain` | 可空 | 覆盖网关域名 |

金额以**元**的两位小数字符串传给网关（与微信/银联的「分」不同），订单号 6 位时间戳格式 `yyyyMMddHHmmss`。

## 子类型与交易类型

| 子类型 | `tradeType` |
| --- | --- |
| `H5` | `H5` |
| `APP` | `APP` |
| 其它（缺省/`WEB`/`JSAPI`） | `PC` |

`device` 固定 `WEB`。

## 已实现

| 方法 | 行为 |
| --- | --- |
| `pay` | `JdPayApi.uniOrder`，响应含 `"success":true` 判受理；`payUrl` 取 `payUrl`，缺失回落 `qrCode` |
| `query` | `JdPayApi.queryOrder`，`tradeState`（缺失回落 `status`）为 `SUCCESS`/`TRADE_SUCCESS` 判成功 |
| `close` | `JdPayApi.revoke`（撤销），响应含 `"success":true` 或 `"code":"0000"` |
| `refund` | `JdPayApi.refund`，`tradeNum` 用退款单号、`oTradeNum` 用原订单号，受理返回 `PROCESSING` |
| `queryRefund` | 复用 `query(channel, refundNo)` 后转成 `RefundResult` |

请求模型用反射摊平成 JSON（字符串值、跳过空值）。

## 边界与未实测

- 京东支付没有独立的「退款查询」接口，`queryRefund` 以退款单号走订单查询，语义是近似实现；需要精确退款状态时请以渠道回调为准。
- 不含回调验签、订单状态机与对账（属 spring 支付业务）。
- 真实资金未验证：需要商户号、RSA 密钥对与 DES 密钥后小额实测。

## 构建

```bash
mvn -o -pl utils-support-pay-parent/utils-support-pay-jdpay-starter -am compile -DskipTests
```

返回 [支付分组](../README.md)。
