# utils-support-pay-qq-starter

QQ 钱包支付 IJPay 实现：统一下单、查单、关单、退款与退款查询。SPI 别名 `qq` / `qqpay`。

## 安装

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-pay-qq-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

依赖 `utils-support-pay-starter` 与 `com.github.javen205:IJPay-QQ`（版本由父 POM 统一 `3.0.0`）。**真实坐标是 `IJPay-QQ`，不存在 `IJPay-QQPay`。**

## 通道识别

- `channelType = QQ`；
- `channelSubType` 为 null 或 `NATIVE`、`JSAPI`、`APP`、`H5`、`MINI_PROGRAM`。

## 凭据与配置

| 项 | 来源 | 说明 |
| --- | --- | --- |
| `appId` | 必填 | 应用 ID |
| `merchantNo` | 必填 | 商户号 |
| `apiKey` | 必填 | 支付密钥（`sign_type=MD5`） |
| `certPath` | 退款必需 | 证书路径，传给 `QqPayApi.orderRefund` |
| `extConfig.domain` | 可空 | 覆盖网关域名 |

金额按分传递；下单带 `time_start`（当前时间），`expireTime` 非空时带 `time_expire`。

## 子类型与交易类型

| 子类型 | `trade_type` |
| --- | --- |
| `JSAPI`、`MINI_PROGRAM` | `JSAPI` |
| `APP` | `APP` |
| `H5` | `MWEB` |
| 其它（缺省/`NATIVE`） | `NATIVE` |

## 已实现

| 方法 | 行为 |
| --- | --- |
| `pay` | `QqPayApi.unifiedOrder`，响应含 `return_code SUCCESS` 判受理；`payUrl` 取 `code_url`，缺失回落 `pay_url` |
| `query` | `QqPayApi.orderQuery`，`trade_state=SUCCESS` 判成功并回填实付金额 |
| `close` | `QqPayApi.closeOrder`，响应含 `return_code SUCCESS` |
| `refund` | `QqPayApi.orderRefund`，`op_user_id` 当前固定 `admin`，受理返回 `PROCESSING` |
| `queryRefund` | `QqPayApi.refundQuery`，`refund_status_0`（缺失回落 `refund_status`） |

## 边界与未实测

- `op_user_id` 固定 `admin`，多操作员场景需要业务侧改造后再用。
- 不含回调验签、订单状态机与对账（属 spring 支付业务）。
- 真实资金未验证：需要真实商户号、支付密钥与 API 证书后小额实测。

## 构建

```bash
mvn -o -pl utils-support-pay-parent/utils-support-pay-qq-starter -am compile -DskipTests
```

返回 [支付分组](../README.md)。
