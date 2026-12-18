模块：utils-support-crypto-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-algorithm-parent/utils-support-crypto-starter｜构建：pom.xml｜最后更新：2026-12-16

## 1. 模块说明

- 一句话定位：系统加密模块：链式设置密钥策略(自定义/绑定服务器)与生命周期(一次性读取即销毁/持久)，密钥隐私存储，数据与配置文件加密，支持密钥文件与 U 盘加密狗(生成/解析)，适配 SpringBoot、FatJar 等运行形态（utils-support-crypto-starter，utils-support-parent-starter/utils-support-extra-parent/utils-support-crypto-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：AutoConfiguration.imports 1 条（com.chua.crypto.support.spring.CryptoAutoConfiguration）；SPI 索引 META-INF/extensions 提供 2 个接口、2 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.network.server.filter.ServerFilter、com.chua.crypto.support.store.SecretKeyStore；消费 SPI：com.chua.crypto.support.store.SecretKeyStore、SecretKeyStore
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.network.server.filter.ServerFilter（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引（实现明细见 §3） |
| SPI 实现组 com.chua.crypto.support.store.SecretKeyStore（1 个实现） | 支持 | META-INF/extensions/com.chua.crypto.support.store.SecretKeyStore 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.network.server.filter.ServerFilter | license | com.chua.crypto.support.license.LicenseServerFilter | utils-support-crypto-starter | 支持 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引登记；本模块源码含实现类 |
| com.chua.crypto.support.store.SecretKeyStore | file | com.chua.crypto.support.store.FileSecretKeyStore | utils-support-crypto-starter | 支持 | META-INF/extensions/com.chua.crypto.support.store.SecretKeyStore 索引登记；本模块源码含实现类 |
| com.chua.crypto.support.store.SecretKeyStore | - | -（消费） | utils-support-crypto-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-extra-parent/utils-support-crypto-starter/src/main/java/com/chua/crypto/support/Crypto.java |
| SecretKeyStore | - | -（消费） | utils-support-crypto-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-extra-parent/utils-support-crypto-starter/src/main/java/com/chua/crypto/support/store/SecretKeyStore.java |

## 4. 任务：已完成

- ~~全仓 `Class.forName` 收口到 `ReflectUtils`~~（2026-12-17，证据：本模块 1 处改为 `ReflectUtils.loadClass(originalMain, false, appLoader)`（`CryptoLauncher`），保留 `ClassNotFoundException` 语义；`mvn -o -q compile -Dmaven.test.skip=true` EXIT=0；BOM=0/严格 UTF-8/U+FFFD=0）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~依赖瘦身：spring-boot/spring-boot-autoconfigure/snakeyaml optional→provided~~（2026-12-14，证据：三者源码直接引用（snakeyaml 按类名存在性探测），转 provided 不传递；`mvn -o -llr clean compile` EXIT=0）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：FileSecretKeyStore、LicenseServerFilter
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 1 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
