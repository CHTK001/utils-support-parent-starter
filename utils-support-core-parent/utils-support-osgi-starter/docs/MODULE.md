模块：utils-support-osgi-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-core-parent/utils-support-osgi-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：Utils Support OSGI Starter - Apache Felix Framework（utils-support-osgi-starter，utils-support-parent-starter/utils-support-core-parent/utils-support-osgi-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：无 Spring 装配入口（纯库；依据：无 AutoConfiguration.imports、无 @SpringBootApplication）
- 协作契约：提供 SPI：无；消费 SPI：com.chua.common.support.objects.acceptance.BeanAcceptance、com.chua.common.support.osgi.BundleApplication
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 公开 API 包 com.chua.osgi.support.source | 支持 | 源码包 com.chua.osgi.support.source（8 个 Java 文件）；无端点、无 SPI 索引 |
| 公开 API 包 com.chua.osgi.support | 支持 | 源码包 com.chua.osgi.support（3 个 Java 文件）；无端点、无 SPI 索引 |
| 公开 API 包 com.chua.osgi.support.proxy | 支持 | 源码包 com.chua.osgi.support.proxy（2 个 Java 文件）；无端点、无 SPI 索引 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.objects.acceptance.BeanAcceptance | - | -（消费） | utils-support-osgi-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-osgi-starter/src/main/java/com/chua/osgi/support/register/impl/OsgiBeanDefinitionRegister.java |
| com.chua.common.support.osgi.BundleApplication | - | -（消费） | utils-support-osgi-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-osgi-starter/src/main/java/com/chua/osgi/support/FelixOsgiLauncher.java |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：com.chua.osgi.support、com.chua.osgi.support.proxy、com.chua.osgi.support.source
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 1 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
