# utils-support-pay-unionpay-starter

银联支付 IJPay 实现：统一下单、查单、关单与退款。SPI 别名 `unionpay` / `union`。

## 安装

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-pay-unionpay-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

依赖 `utils-support-pay-starter` 与 `com.github.javen205:IJPay-UnionPay`（版本由父 POM 统一 `3.0.0`）。

## 通道识别

- `channelType = UNIONPAY`；
- `channelSubType` 为 null 或 `NATIVE`、`JSAPI`、`APP`、`MINI_PROGRAM`、`H5`、`WEB`、`WAP`。

## 子类型到网关服务代码

IJPay 的 `ServiceEnum` 只暴露枚举名，网关要的是服务代码，因此实现内按枚举名映射（不能拿枚举名当网关值）：

| 子类型 | 服务代码 |
| --- | --- |
| `APP` | `pay.weixin.raw.app` |
| `NATIVE` | `unified.trade.native` |
| `JSAPI`、`MINI_PROGRAM` | `pay.weixin.jspay` |
| `H5`、`WEB`、`WAP` | `pay.unionpay.jspay` |
| 缺省 | `pay.weixin.jspay` |

查单/关单/退款/退款查询分别固定 `unified.trade.query`、`unified.trade.close`、`unified.trade.refund`、`unified.trade.refundquery`。

## 凭据与配置

| 项 | 来源 | 说明 |
| --- | --- | --- |
| `merchantNo` | 必填 | 银联商户号 |
| `apiKey` | 必填 | 商户 API 密钥（`sign_type=MD5`） |
| `appId` | 可选 | 部分服务需要，透传到网关 |
| `extConfig.serverUrl` | 可空 | 网关地址；缺省 `https://gateway.95516.com/gateway/api/payTrans.do` |

金额按分传递；`nonce_str` 每次随机，`time_start` 取当前时间 `yyyyMMddHHmmss`。

## 使用

```java
PaymentChannel channel = PaymentChannels.get("unionpay");
PaymentResult result = channel.pay(config, request);   // payUrl 取 code_url / pay_url / qr_code
```

## 已实现

| 方法 | 行为 |
| --- | --- |
| `pay` | `UnionPayApi.execution` 统一网关下单，响应含 `SUCCESS` 判受理 |
| `query` | 查单，`trade_state`（缺失回落 `result_code`）为 `SUCCESS` 判成功 |
| `close` | 关单，响应含 `SUCCESS` 返回 true |
| `refund` | 退款，受理返回 `PROCESSING` |
| `queryRefund` | `refund_status`（缺失回落 `result_code`） |

请求组装用反射把 IJPay 模型 getter 摊平成参数表（跳过空值）。

## 边界与未实测

- 对账文件下载（`BILL_*` 服务代码）在映射表内，但本实现未提供对账入口。
- 微信/支付宝通道经银联侧落地，需要银联开通对应产品权限。
- 不含回调验签、订单状态机与对账（属 spring 支付业务）。
- 真实资金未验证：需要真实商户号与密钥后小额实测。

## 构建

```bash
mvn -o -pl utils-support-pay-parent/utils-support-pay-unionpay-starter -am compile -DskipTests
```

返回 [支付分组](../README.md)。
