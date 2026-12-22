模块：utils-support-pay-wechat-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-pay-parent/utils-support-pay-wechat-starter｜构建：pom.xml｜最后更新：2026-12-22

## 1. 模块说明

- 一句话定位：微信支付 IJPay 实现，同一实现内支持 API v3（默认）与 API v2（`extConfig.apiVersion=v2`），覆盖 NATIVE/JSAPI/小程序/H5/APP/付款码。
- 依赖方向：上游（本模块依赖）`utils-support-pay-starter` 契约、`IJPay-WxPay`（传递 `IJPay-Core`）；下游为 spring 支付模块（仅经契约调用）。
- 边界：归本模块的是微信下单/查单/关单/退款/退款查询的协议实现；不归属的是订单落库、状态机与回调业务处理（spring）。
- 装配入口：`META-INF/extensions/com.chua.payment.spi.PaymentChannel`（`wx=` / `wechat=`）。
- 协作契约（与相邻模块）：入参 `PaymentChannelConfig`（appId/merchantNo/apiKey/privateKey/certPath/notifyUrl/extConfig），出参 `PaymentResult`/`RefundResult`。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| NATIVE 扫码下单（v3 默认 / v2 MWEB 之外 NATIVE） | 支持 | `WechatPaymentChannel#payV3` 调 `WxPayV3Api#nativePay`；v2 走 `WxPayApi.pushOrder`；探针 `WECHAT/NATIVE = true` |
| JSAPI / 小程序下单 | 支持 | `payV3` 调 `jsapiPay` / `miniProgramPay`，v2 `trade_type=JSAPI` + `openid`；探针 `WECHAT/JSAPI`、`MINI_PROGRAM` = true |
| H5 下单 | 支持 | `payV3` 调 `h5Pay`，v2 `trade_type=MWEB`；探针 `WECHAT/H5 = true` |
| APP 下单 | 支持 | `payV3` 调 `appPay`，v2 `trade_type=APP`；探针 `WECHAT/APP = true` |
| 查单 / 关单 | 支持 | `query`（`queryByOutTradeNo` / `WxPayApi.orderQuery`）、`close`（`closeOrder` / `WxPayApi.closeOrder`） |
| 退款 / 退款查询 | 支持 | `refundV3`（`RefundModel`）、`refundV2`（`orderRefund` 需 certPath）、`queryRefund`（`refundQueryByOutRefundNo` / `orderRefundQuery`） |
| 易支付（EPAY）复用本实现 | 支持 | `supports` 同时接受 `EPAY`，与既有「易支付走微信通道」口径一致；探针 `EPAY/JSAPI = true impl=WechatPaymentChannel` |
| 真实资金闭环（下单→付款→回调→退款） | 未实测 | 缺微信商户号与 APIv3 密钥/证书，属凭据前置；不得据编译通过声称已通 |
| 平台证书自动下载/轮换 | 不支持 | 设计排除：`WxPayV3ApiConfig` 只接受已提供的私钥与证书序列号，不做证书下载 |
| 商户资金账户余额查询 | 支持（真实链路未实测） | `WechatPaymentChannel#queryBalance`：v3 走 `WxPayV3Api.executeWithQuery(GET, EcommerceApiEnum.QUERY_MERCHANT_BALANCE, Map.of(), accountType)`（路径 `/v3/merchant/fund/balance/%s`），读 `available_amount`/`pending_amount`（分，`parseFen` 解析）；v2 或缺私钥/证书序列号显式返回 unsupported/failed |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| `com.chua.payment.spi.PaymentChannel` | `wx` / `wechat` | `com.chua.pay.wechat.support.WechatPaymentChannel` | utils-support-pay-wechat-starter | 支持 | 索引 `META-INF/extensions/com.chua.payment.spi.PaymentChannel`；探针 `EXTENSIONS` 含 `WX`/`WECHAT`，`IMPL_OK` |

## 4. 任务：已完成

- ~~八文件限定效率与默认 Locale 语义复核：WechatPaymentChannel~~（2026-12-22，证据：全文 1–543 行五维审阅；仅在 EXPIRE_FORMAT 的 1 个使用点读取当前 FORMAT Locale，null 返回与并发新增内容保留；模块离线 `compile -DskipTests -Dmaven.test.skip=true` BUILD SUCCESS、真实 EXIT=0；核心 Java 双 Locale 对照 30 项通过、EXIT=0；源码及文档 BOM/NOT_UTF8/FFFD=0；最终源码 git diff 仅 1 行替换。未测真实资金链路与性能 A/B。）

- ~~微信 v2/v3 双协议实现与 SPI 注册~~（2026-12-15，证据：`mvn -o install` SUCCESS；`temp/payment-ui-accept/spi-probe-result.txt` 五个子类型均 true、实现可加载）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 小程序端调起接口未提供：需要小程序 SDK（`wx.requestPayment` 封装），后续版本给；本模块当前只产出服务端下单参数（`prepay_id`），客户端调起能力未标支持。
- v2 退款依赖 `certPath`（`WxPayApi.orderRefund(..., certPath, null)`）：未提供证书时 v2 退款会失败，需在渠道配置里显式给出证书路径；真实退款未实测。

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`WechatPaymentChannel`（唯一实现类，协议分支集中在 `payV3`/`payV2`/`refundV3`/`refundV2`）。
- 当前有效口径：v3 需 `appId + merchantNo + privateKey(PEM) + extConfig.merchantSerialNo`；v2 需 `appId + merchantNo + apiKey`。`apiVersion` 缺省为 v3。
- 易踩坑：v3 私钥必须是 PEM 且能被 PKCS8 解析（`parsePrivateKey` 只识别含 `PRIVATE KEY` 的文本）；金额一律按分传（`movePointRight(2)`，非整分抛异常）。
- 最近一次大任务结论：协议实现完成并通过 SPI 目录验证，资金链路待凭据。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
