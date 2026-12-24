模块：utils-support-captcha-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-algorithm-parent/utils-support-captcha-starter｜构建：pom.xml｜最后更新：2026-12-24

## 1. 模块说明

- 一句话定位：验证码模块（utils-support-captcha-starter，utils-support-parent-starter/utils-support-algorithm-parent/utils-support-captcha-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 1 个接口、2 条实现登记
- 协作契约：提供 SPI：com.chua.captcha.support.CaptchaParser；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.captcha.support.CaptchaParser（2 个实现） | 支持 | META-INF/extensions/com.chua.captcha.support.CaptchaParser 索引（实现明细见 §3） |
| 第三方人机验证服务端校验（阿里云 2.0 / 极验 4 / 腾讯云 / Turnstile） | 支持 | `com.chua.captcha.verify.CaptchaVerifiers` 门户 + 4 个实现；`CaptchaVerifiersTest` 15/15（本机桩服务断言签名与结果码） |
| 统一登录验证门户（graphical / totp / 四家第三方） | 支持 | `com.chua.captcha.verify.Verifications`；`VerificationsTest` 11/11 |
| 图形验证码答案存储（内存默认，宿主可覆盖为共享存储） | 支持 | `CaptchaCodeStore` + `MemoryCaptchaCodeStore`（TTL + 容量淘汰） |
| 登录页全控件人眼级浏览器验收 | 支持 | 194 真实后端 + 真实 Redis，后端 4/4、浏览器 19/19、补充 6/6（29/29）；报告 `D:\ch\验收报告\04-系统\登录验证码与动态口令\登录验证码与动态口令.md` |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.captcha.support.CaptchaParser | captcha-run | com.chua.captcha.support.CaptchaRunClient | utils-support-captcha-starter | 支持 | META-INF/extensions/com.chua.captcha.support.CaptchaParser 索引登记；本模块源码含实现类 |
| com.chua.captcha.support.CaptchaParser | yescaptcha | com.chua.captcha.support.YesCaptchaClient | utils-support-captcha-starter | 支持 | META-INF/extensions/com.chua.captcha.support.CaptchaParser 索引登记；本模块源码含实现类 |
| com.chua.captcha.verify.CaptchaVerifier | aliyun / aliyun-captcha / captcha2 | com.chua.captcha.verify.support.AliyunCaptchaVerifier | utils-support-captcha-starter | 支持 | META-INF/extensions/com.chua.captcha.verify.CaptchaVerifier 索引 + `@Spi` |
| com.chua.captcha.verify.CaptchaVerifier | geetest / gt4 | com.chua.captcha.verify.support.GeetestCaptchaVerifier | utils-support-captcha-starter | 支持 | 同上索引 |
| com.chua.captcha.verify.CaptchaVerifier | tencent / tcaptcha / qcloud | com.chua.captcha.verify.support.TencentCaptchaVerifier | utils-support-captcha-starter | 支持 | 同上索引 |
| com.chua.captcha.verify.CaptchaVerifier | turnstile | com.chua.captcha.verify.support.TurnstileCaptchaVerifier | utils-support-captcha-starter | 支持 | 同上索引 |
| com.chua.captcha.verify.LoginVerification | graphical / image / captcha | com.chua.captcha.verify.support.GraphicalVerification | utils-support-captcha-starter | 支持 | META-INF/extensions/com.chua.captcha.verify.LoginVerification 索引 + `@Spi` |
| com.chua.captcha.verify.LoginVerification | totp / authenticator | com.chua.captcha.verify.support.TotpVerification | utils-support-captcha-starter | 支持 | 同上索引 |

## 4. 任务：已完成

- ~~CaptchaParserTest 清理注册空洞用例~~（2026-12-24，证据：`CaptchaParserTest` 2/2（无凭据提交显式失败 + 未知任务查询失败响应）；删除纯 SPI 注册/实现类型用例；`mvn -o -f utils-support-parent-starter/pom.xml -pl utils-support-algorithm-parent/utils-support-captcha-starter test -Dtest=CaptchaParserTest -Dmaven.test.skip=false -DskipTests=false`）
- ~~人机校验并入本模块：独立 `utils-support-captcha-verify-starter` 的 `com.chua.captcha.verify.*`（门户 `Verifications`/`CaptchaVerifiers`、SPI、四家实现、图形与 TOTP、答案存储）整体并入 `utils-support-captcha-starter`，测试随迁（26/26），包名与 SPI 索引不变~~（2026-12-17，证据：`mvn -o test` 29/29（3 parser + 26 verify）；`mvn -o install` 后 `spring-support-common-starter` `BUILD SUCCESS`）
- ~~登录页全控件人眼级浏览器验收（194 真实后端 + 真实 Redis）~~（2026-12-17，证据：29/29，报告 `D:\ch\验收报告\04-系统\登录验证码与动态口令\`，13 张截图 + `results*.json`）
- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- **人机校验与打码解析同模块（2026-12-17）**：本模块现在两类能力并存——`com.chua.captcha.support`（打码平台客户端 `CaptchaParser`：把别人的验证码交给 yescaptcha/captcha-run 解）与 `com.chua.captcha.verify`（自家登录的验证：`Verifications` 门户 + 图形/TOTP/四家第三方）。**登录链路只允许走 `verify` 包的门户**；`support` 包只用于自动化/测试里解第三方验证码，不要混进登录业务。
- **包名与 SPI 索引保持稳定**：并入时没有改 `com.chua.captcha.verify.*` 与两个 `META-INF/extensions` 文件，spring 侧依赖的类与别名不受影响；`utils-support-captcha-verify-starter` 坐标已删除，宿主改为依赖本模块。
- **验收口径**：登录页验收必须是真实后端 + 真实答案存储；测试探针从 Redis `captcha:code:<key>` 读答案属测试插桩，产品代码不得暴露答案（`/v1/captcha` 只回标识 + Base64）。报告见 `D:\ch\验收报告\04-系统\登录验证码与动态口令\`。

- 关键类/入口：CaptchaRunClient、YesCaptchaClient
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 1 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
