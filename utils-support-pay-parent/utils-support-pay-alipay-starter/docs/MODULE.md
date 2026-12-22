模块：utils-support-pay-alipay-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-pay-parent/utils-support-pay-alipay-starter｜构建：pom.xml｜最后更新：2026-12-16

## 1. 模块说明

- 一句话定位：支付宝 IJPay 实现，覆盖电脑网站（WEB）、手机网站（WAP）、APP 与当面付扫码（FACE_TO_FACE）。
- 依赖方向：上游（本模块依赖）`utils-support-pay-starter`、`IJPay-AliPay`（传递 `alipay-sdk-java`、`bcprov`、`dom4j`、`fastjson`、`okhttp`）；下游为 spring 支付模块（仅经契约）。
- 边界：归本模块的是支付宝各产品下单/查单/关单/退款协议；不归属的是退款通知验签与订单状态推进（spring `PaymentNotifyServiceImpl`）。
- 装配入口：`META-INF/extensions/com.chua.payment.spi.PaymentChannel`（`ali=` / `alipay=`）。
- 协作契约（与相邻模块）：`PaymentChannelConfig`（appId/privateKey/publicKey/sandboxMode/extConfig.serverUrl、signType、charset）→ `PaymentResult`。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 电脑网站支付（返回表单 HTML） | 支持 | `payWeb` 调 `AliPayApi#tradePage(model, notifyUrl, returnUrl)`；探针 `ALIPAY/WEB = true impl=AlipayPaymentChannel` |
| 手机网站支付 | 支持 | `payWap` 调 `AliPayApi#wapPayStr`；探针 `ALIPAY/WAP = true` |
| APP 支付 | 支持 | `payApp` 调 `AliPayApi#appPayToResponse`；探针 `ALIPAY/APP = true` |
| 当面付（扫码，返回 qr_code） | 支持 | `payFace` 调 `AliPayApi#tradePrecreatePayToResponse`；探针 `ALIPAY/FACE_TO_FACE = true` |
| 查单 / 关单 / 退款 / 退款查询 | 支持 | `query`（`tradeQueryToResponse`）、`close`（`tradeCloseToResponse`）、`refund`（`tradeRefundToResponse`）、`queryRefund`（`tradeRefundQueryToResponse`） |
| 沙箱网关切换 | 支持 | `sandboxMode=1` → `openapi-sandbox.dl.alipaydev.com/gateway.do`（旧域名 `openapi.alipaydev.com` 证书 2026-06-05 过期，2026-12-17 复验仍过期；新域证书有效到 2027-05-23，实测返回真实网关报文）；`extConfig.serverUrl` 优先覆盖 |
| 真实资金闭环 | 未实测 | 缺生产/沙箱应用私钥与公钥（194 渠道 1 为沙箱位；私钥在库内加密存储，裸库导出无法直接调上游），不得标已通 |
| 商户资金账户余额查询 | 支持（真实链路未实测） | `AlipayPaymentChannel#queryBalance`：缺 `extConfig.balanceAccountType` 直接 unsupported；否则 `AliPayApiConfig#getAliPayClient().execute(AlipayFundAccountQueryRequest)`，读 `available_amount`/`freeze_amount`/`total_amount`；异常分 `AlipayApiException` 与通用 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| `com.chua.payment.spi.PaymentChannel` | `ali` / `alipay` | `com.chua.pay.alipay.support.AlipayPaymentChannel` | utils-support-pay-alipay-starter | 支持 | 索引 + 探针 `EXTENSIONS` 含 `ALI`/`ALIPAY`，四个子类型 true，`IMPL_OK` |

## 4. 任务：已完成

- ~~支付宝四产品 SPI 实现与静态 API 适配~~（2026-12-15，证据：`mvn -o install` SUCCESS；探针 `PASS=16/16` 含四个 ALIPAY 子类型，`IMPL_LOADED=7/7`）
- ~~沙箱网关换域（旧域证书过期）~~（2026-12-17，证据：`openapi.alipaydev.com` 证书 `NotAfter=2026-06-05` 已过期；`openapi-sandbox.dl.alipaydev.com` 证书有效到 2027-05-23；`mvn -o clean install` BUILD SUCCESS；**19127 真实链路**：沙箱渠道凭据自检返回「交易不存在」（签名被上游受理），0.01 元预下单表单 `action` 指向新域、无 TLS 错误）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 生产网关小额真单未验收：前置条件是生产 AppID + 应用私钥 + 支付宝公钥到位，且回调地址公网可达。

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`AlipayPaymentChannel`；配置经 `AliPayApiConfig.builder().build()`（该类无公开构造器），调用前必须 `AliPayApiConfigKit.setThreadLocalAliPayApiConfig`，`finally` 里 `removeApiConfig`。
- 当前有效口径：IJPay 支付宝是静态 API + ThreadLocal 配置；`AliPayApiConfig` 无 `setFormat`，不要试图设置 format。
- 易踩坑：`AlipayTradePrecreateResponse` 没有 `getTradeNo()`（预下单无交易号），只能取 `getQrCode()`；金额按元字符串（`setScale(2)`）传。
- 最近一次大任务结论：支付宝由 spring 原实现迁移到本模块，spring 侧只保留退款通知验签与收口。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
