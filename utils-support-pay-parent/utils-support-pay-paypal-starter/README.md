# utils-support-pay-paypal-starter

PayPal IJPay 实现：Orders API 创建订单与查单、退款。SPI 别名 `paypal`。

## 安装

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-pay-paypal-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

依赖 `utils-support-pay-starter` 与 `com.github.javen205:IJPay-PayPal`（版本由父 POM 统一 `3.0.0`）。

## 通道识别

- `channelType = PAYPAL`；
- `channelSubType` 为 null 或 `WEB`、`H5`、`APP`、`JSAPI`。

## 凭据与配置

| 项 | 来源 | 说明 |
| --- | --- | --- |
| Client ID | `appId`，缺失回落 `extConfig.clientId` | OAuth 客户端 ID |
| Secret | `apiKey`，缺失回落 `extConfig.secret` 或 `privateKey` | OAuth 密钥 |
| `sandboxMode = 1` | 沙箱 | 传给 `PayPalApiConfig.setSandBox` |
| `extConfig.domain` | 可空 | 覆盖 API 域名 |
| `extConfig.currency` | 缺省 `USD` | 币种；其次取 `request.currency` |

金额按元、两位小数字符串传递。

## 已实现

| 方法 | 行为 |
| --- | --- |
| `pay` | 组装 Orders `intent=CAPTURE` 请求（`purchase_units[0].amount`），`payUrl` 为 `rel=approve` 的授权链接 |
| `query` | `PayPalApi.queryOrder`，仅 `status=COMPLETED` 判成功 |
| `close` | 恒返回 `false`：PayPal Orders 没有关单语义，未捕获订单直接作废 |
| `refund` | `PayPalApi.refund`，**必须**提供 `tradeNo`（capture id），受理返回 `PROCESSING` |
| `queryRefund` | `PayPalApi.refundQuery`，需 `refundNo`（refund id） |

订单创建请求里 `application_context.return_url` 取 `channel.returnUrl`，`cancel_url` 取 `request.notifyUrl`（当前实现口径）；两者都需要公网可达地址才能在浏览器完成授权跳转。

## 边界与未实测

- 未实现 capture 动作：创建订单只拿到授权链接，捕获需由业务侧或上游完成（本模块 `query` 的 `COMPLETED` 代表已捕获）。
- 不含 Webhook 验签、订单状态机与对账（属 spring 支付业务）。
- 真实资金未验证：需要真实 Client ID/Secret 与沙箱/生产账号后小额实测。

## 构建

```bash
mvn -o -pl utils-support-pay-parent/utils-support-pay-paypal-starter -am compile -DskipTests
```

返回 [支付分组](../README.md)。
