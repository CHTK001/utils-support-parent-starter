模块：utils-support-pay-unionpay-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-pay-parent/utils-support-pay-unionpay-starter｜构建：pom.xml｜最后更新：2026-12-22

## 1. 模块说明

- 一句话定位：银联支付 IJPay 实现，覆盖统一下单、查单、关单、退款与退款查询（网关 XML 报文）。
- 依赖方向：上游（本模块依赖）`utils-support-pay-starter`、`IJPay-UnionPay`；下游为 spring 支付模块（仅经契约）。
- 边界：归本模块的是银联网关协议实现（service 代码、签名参数、XML 解析）；不归属的是商户台账与订单编排（spring）。
- 装配入口：`META-INF/extensions/com.chua.payment.spi.PaymentChannel`（`unionpay=` / `union=`）。
- 协作契约（与相邻模块）：`PaymentChannelConfig`（merchantNo/apiKey/extConfig.serverUrl）→ `PaymentResult`。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 统一下单（NATIVE/JSAPI/APP/H5） | 支持 | `pay` 按子类型映射 `ServiceEnum`（NATIVE / WEI_XIN_JS_PAY / WEI_XIN_APP_PAY / UNION_JS_PAY），调 `UnionPayApi#execution(gateway, params)`；探针 `UNIONPAY/NATIVE = true impl=UnionPayPaymentChannel` |
| service 代码映射（禁止拿枚举名当网关值） | 支持 | `serviceCode(ServiceEnum)` 显式映射 16 个 `unified.trade.*` / `pay.*` 字符串（IJPay 只暴露 `toString`=枚举名） |
| 查单 / 关单 | 支持 | `query` 用 `QUERY` 服务、`close` 用 `CLOSE` 服务 |
| 退款 / 退款查询 | 支持 | `refund`（`RefundModel` + `REFUND` 服务）、`queryRefund`（`REFUND_QUERY` 服务） |
| 网关地址覆盖 | 支持 | `extConfig.serverUrl` 优先，缺省 `https://gateway.95516.com/gateway/api/payTrans.do` |
| 对账单下载 | 不支持 | 设计排除：本模块不实现 BILL_* 服务；对账归 spring `ReconciliationServiceImpl` 自行下载解析 |
| 真实资金闭环 | 未实测 | 缺银联商户号与 API 密钥，属凭据前置 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| `com.chua.payment.spi.PaymentChannel` | `unionpay` / `union` | `com.chua.pay.unionpay.support.UnionPayPaymentChannel` | utils-support-pay-unionpay-starter | 支持 | 索引 + 探针 `EXTENSIONS` 含 `UNIONPAY`/`UNION`，`UNIONPAY/NATIVE = true`，`IMPL_OK` |

## 4. 任务：已完成

- ~~限定文件全文效率复核与默认 Locale 语义保留~~（2026-12-22，证据：UnionPayPaymentChannel 全文五维审阅；保留 TRADE_TIME_FORMAT，2 个使用点按当前 FORMAT Locale 调整、null 过期时间仍返回 null；`mvn -o -f <本模块>/pom.xml compile -DskipTests -Dmaven.test.skip=true` BUILD SUCCESS、真实 EXIT=0；核心 Java 双 Locale 格式化/解析对照 30 项通过、EXIT=0；编码 BOM/NOT_UTF8/FFFD 均为 0。未测性能 A/B 与真实支付链路。）

- ~~银联 SPI 实现（含 service 代码映射修正）~~（2026-12-15，证据：`mvn -o install` SUCCESS；探针 16/16、`IMPL_LOADED=7/7`）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 真实下单/退款未验收：前置条件为银联商户凭据；对账服务（BILL_*）如需接入要单独补实现，当前不支持。

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`UnionPayPaymentChannel`（`toParams` 反射把模型 getter 摊平成网关参数）。
- 当前有效口径：`ServiceEnum.toString()` 返回枚举名，**不是**网关 service 值，必须走 `serviceCode(...)` 映射表；签名类型固定 MD5，版本 2.0，charset UTF-8。
- 易踩坑：`UnionPayApi` 只有 `execution(url, params)` 与 `buildAuthUrl`，没有便捷下单方法；网关地址必须显式给 `payTrans.do`，否则会打到错误端点。
- 最近一次大任务结论：新增模块，编译与 SPI 目录通过；资金链路待凭据。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
