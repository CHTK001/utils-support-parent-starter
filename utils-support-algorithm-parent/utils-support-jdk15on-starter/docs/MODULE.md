模块：utils-support-jdk15on-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-algorithm-parent/utils-support-jdk15on-starter｜构建：pom.xml｜最后更新：2026-12-16

## 1. 模块说明

- 一句话定位：国密算法支持模块：SM2、SM3、SM4 等基于 BouncyCastle 的加密实现（utils-support-jdk15on-starter，utils-support-parent-starter/utils-support-extra-parent/utils-support-jdk15on-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 9 个接口、25 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.lang.algorithm.cipher.DesedeSymmetricCipher、com.chua.common.support.lang.algorithm.cipher.EciesHybridCipher、com.chua.common.support.lang.algorithm.cipher.HpkeHybridCipher、com.chua.common.support.lang.algorithm.cipher.NoekeonSymmetricCipher、com.chua.common.support.lang.algorithm.cipher.PublicKeyDeriver、com.chua.common.support.lang.algorithm.cipher.RsaAsymmetricCipher、com.chua.common.support.lang.algorithm.cipher.Sm2AsymmetricCipher、com.chua.common.support.lang.algorithm.cipher.Sm4SymmetricCipher 等 9 项；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.lang.algorithm.cipher.DesedeSymmetricCipher（3 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.DesedeSymmetricCipher 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.algorithm.cipher.EciesHybridCipher（3 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.EciesHybridCipher 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.algorithm.cipher.HpkeHybridCipher（3 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.HpkeHybridCipher 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.algorithm.cipher.NoekeonSymmetricCipher（3 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.NoekeonSymmetricCipher 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.algorithm.cipher.PublicKeyDeriver（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.PublicKeyDeriver 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.algorithm.cipher.RsaAsymmetricCipher（3 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.RsaAsymmetricCipher 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.algorithm.cipher.Sm2AsymmetricCipher（3 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.Sm2AsymmetricCipher 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.algorithm.cipher.Sm4SymmetricCipher（3 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.Sm4SymmetricCipher 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.algorithm.cipher.TwofishSymmetricCipher（3 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.TwofishSymmetricCipher 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.lang.algorithm.cipher.DesedeSymmetricCipher | bc | com.chua.jdk15on.support.crypto.BcDesedeSymmetricCipher | utils-support-jdk15on-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.DesedeSymmetricCipher 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.algorithm.cipher.DesedeSymmetricCipher | bce | com.chua.jdk15on.support.crypto.BcDesedeSymmetricCipher | utils-support-jdk15on-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.DesedeSymmetricCipher 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.algorithm.cipher.DesedeSymmetricCipher | bouncycastle | com.chua.jdk15on.support.crypto.BcDesedeSymmetricCipher | utils-support-jdk15on-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.DesedeSymmetricCipher 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.algorithm.cipher.EciesHybridCipher | bc | com.chua.jdk15on.support.crypto.BcEciesHybridCipher | utils-support-jdk15on-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.EciesHybridCipher 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.algorithm.cipher.EciesHybridCipher | bce | com.chua.jdk15on.support.crypto.BcEciesHybridCipher | utils-support-jdk15on-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.EciesHybridCipher 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.algorithm.cipher.EciesHybridCipher | bouncycastle | com.chua.jdk15on.support.crypto.BcEciesHybridCipher | utils-support-jdk15on-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.EciesHybridCipher 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.algorithm.cipher.HpkeHybridCipher | bc | com.chua.jdk15on.support.crypto.BcHpkeHybridCipher | utils-support-jdk15on-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.HpkeHybridCipher 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.algorithm.cipher.HpkeHybridCipher | bce | com.chua.jdk15on.support.crypto.BcHpkeHybridCipher | utils-support-jdk15on-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.HpkeHybridCipher 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.algorithm.cipher.HpkeHybridCipher | bouncycastle | com.chua.jdk15on.support.crypto.BcHpkeHybridCipher | utils-support-jdk15on-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.HpkeHybridCipher 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.algorithm.cipher.NoekeonSymmetricCipher | bc | com.chua.jdk15on.support.crypto.BcNoekeonSymmetricCipher | utils-support-jdk15on-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.NoekeonSymmetricCipher 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.algorithm.cipher.NoekeonSymmetricCipher | bce | com.chua.jdk15on.support.crypto.BcNoekeonSymmetricCipher | utils-support-jdk15on-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.NoekeonSymmetricCipher 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.algorithm.cipher.NoekeonSymmetricCipher | bouncycastle | com.chua.jdk15on.support.crypto.BcNoekeonSymmetricCipher | utils-support-jdk15on-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.NoekeonSymmetricCipher 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.algorithm.cipher.PublicKeyDeriver | rsa | com.chua.jdk15on.support.crypto.BcRsaAsymmetricCipher | utils-support-jdk15on-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.PublicKeyDeriver 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.algorithm.cipher.RsaAsymmetricCipher | bc | com.chua.jdk15on.support.crypto.BcRsaAsymmetricCipher | utils-support-jdk15on-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.RsaAsymmetricCipher 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.algorithm.cipher.RsaAsymmetricCipher | bce | com.chua.jdk15on.support.crypto.BcRsaAsymmetricCipher | utils-support-jdk15on-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.RsaAsymmetricCipher 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.algorithm.cipher.RsaAsymmetricCipher | bouncycastle | com.chua.jdk15on.support.crypto.BcRsaAsymmetricCipher | utils-support-jdk15on-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.RsaAsymmetricCipher 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.algorithm.cipher.Sm2AsymmetricCipher | bc | com.chua.jdk15on.support.crypto.BcSm2AsymmetricCipher | utils-support-jdk15on-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.Sm2AsymmetricCipher 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.algorithm.cipher.Sm2AsymmetricCipher | bce | com.chua.jdk15on.support.crypto.BcSm2AsymmetricCipher | utils-support-jdk15on-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.Sm2AsymmetricCipher 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.algorithm.cipher.Sm2AsymmetricCipher | bouncycastle | com.chua.jdk15on.support.crypto.BcSm2AsymmetricCipher | utils-support-jdk15on-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.Sm2AsymmetricCipher 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.algorithm.cipher.Sm4SymmetricCipher | bc | com.chua.jdk15on.support.crypto.BcSm4SymmetricCipher | utils-support-jdk15on-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.Sm4SymmetricCipher 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.algorithm.cipher.Sm4SymmetricCipher | bce | com.chua.jdk15on.support.crypto.BcSm4SymmetricCipher | utils-support-jdk15on-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.Sm4SymmetricCipher 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.algorithm.cipher.Sm4SymmetricCipher | bouncycastle | com.chua.jdk15on.support.crypto.BcSm4SymmetricCipher | utils-support-jdk15on-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.Sm4SymmetricCipher 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.algorithm.cipher.TwofishSymmetricCipher | bc | com.chua.jdk15on.support.crypto.BcTwofishSymmetricCipher | utils-support-jdk15on-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.TwofishSymmetricCipher 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.algorithm.cipher.TwofishSymmetricCipher | bce | com.chua.jdk15on.support.crypto.BcTwofishSymmetricCipher | utils-support-jdk15on-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.TwofishSymmetricCipher 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.algorithm.cipher.TwofishSymmetricCipher | bouncycastle | com.chua.jdk15on.support.crypto.BcTwofishSymmetricCipher | utils-support-jdk15on-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.TwofishSymmetricCipher 索引登记；本模块源码含实现类 |

## 4. 任务：已完成

- ~~codec 接口改名与新接口落盘（BC 实现类与 SPI 索引同步改名、补 `PublicKeyDeriver` 的 `rsa` 别名、RSA 只收 2048/4096 位）~~（2026-12-14，证据：BcCipherPortalTest 12/12 PASS；本模块 mvn -o install EXIT=0；common CipherTest 9/9 PASS）
- ~~HMAC-SM3 BC 往返（注册 BC 提供者后 HmacSM3 真往返与直算一致）~~（2026-12-14，证据：BcHmacPortalTest 1/1 PASS；与 BcCipherPortalTest 合计 13/13 PASS）
- ~~JDK 原生其余算法的 BC 侧复核（Ed448 派生与 SHAKE 改走 common 原生 ShakeXof 后，本模块只负责 BC 算法实现回归）~~（2026-12-14，证据：BcCipherPortalTest 12/12 与 BcHmacPortalTest 1/1 本轮复跑全过；本模块 mvn -o install EXIT=0）
- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`BcSm2AsymmetricCipher`、`BcSm4SymmetricCipher`、`BcRsaAsymmetricCipher`（同时实现 `PublicKeyDeriver`）、`BcEciesHybridCipher`、`BcHpkeHybridCipher`、`BcTwofishSymmetricCipher`、`BcNoekeonSymmetricCipher`、`BcDesedeSymmetricCipher`。
- 当前有效口径：8 个实现类全部 `@Spi({"bc","bouncycastle"})`，索引同名登记三别名；RSA 只收 2048/4096 位（1024 显式拒绝）；ECIES 只走 `encrypt/decrypt` 一步式、不暴露 KEM 原语，KEM 原语形态走 `HpkeHybridCipher`。Ed448 与 SHAKE 的任意长度输出已由 common-starter 的原生 `ShakeXof`（FIPS 202）承担，本模块不再是其运行时依赖。
- 易踩坑：实现类改名须同步 `META-INF/extensions/<接口FQN>` 文件名、行内别名与 native-image `reflect-config.json`，漏一处 SPI 静默取不到；Ed25519 无 BC 实现、只有 common-starter 的 JDK 实现，本模块不要再写第二份。Ed448 钳制与 SHAKE 任意长度输出走 common 的原生 `ShakeXof`，不要在本模块再加 BC `SHAKEDigest` 反射桥。
- 最近一次大任务结论：2026-12-14 codec 三级接口与 JDK 原生全套定版（含 Ed448 按 RFC 8032 的 d=-39081/a=1/正确钳制并改原生 ShakeXof、PBKDF2 五档门户构造传参、ECDSA 门户别名与 JCA 名分离；证据：common 四类门户 26 跑 0 败 1 跳、BC 两类 13/13、手工探针 27/27、两模块 install EXIT=0、下游五模块 compile EXIT=0）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
