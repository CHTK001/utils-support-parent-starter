模块：utils-support-extra-parent｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-extra-parent｜构建：pom.xml｜最后更新：2026-12-15

## 1. 模块说明

- 一句话定位：扩展模块父模块：ASM、AST、验证码等（utils-support-extra-parent，utils-support-parent-starter/utils-support-extra-parent）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：无 Spring 装配入口（纯库；依据：无 AutoConfiguration.imports、无 @SpringBootApplication）
- 协作契约：提供 SPI：无；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 聚合子模块 utils-support-affinity-starter | 支持 | 构建清单 modules/workspaces：utils-support-affinity-starter（2026-12-15 自 core-parent 迁入） |
| 聚合子模块 utils-support-asm-starter | 支持 | 构建清单 modules/workspaces：utils-support-asm-starter |
| 聚合子模块 utils-support-ast-starter | 支持 | 构建清单 modules/workspaces：utils-support-ast-starter |
| 聚合子模块 utils-support-captcha-starter | 支持 | 构建清单 modules/workspaces：utils-support-captcha-starter |
| 聚合子模块 utils-support-crypto-starter | 支持 | 构建清单 modules/workspaces：utils-support-crypto-starter |
| 聚合子模块 utils-support-desktop-starter | 支持 | 构建清单 modules/workspaces：utils-support-desktop-starter |
| 聚合子模块 utils-support-enhance-starter | 支持 | 构建清单 modules/workspaces：utils-support-enhance-starter |
| 聚合子模块 utils-support-flow-starter | 支持 | 构建清单 modules/workspaces：utils-support-flow-starter |
| 聚合子模块 utils-support-jdk15on-starter | 支持 | 构建清单 modules/workspaces：utils-support-jdk15on-starter |
| 聚合子模块 utils-support-multipart-starter | 支持 | 构建清单 modules/workspaces：utils-support-multipart-starter |
| 聚合子模块 utils-support-oshi-starter | 支持 | 构建清单 modules/workspaces：utils-support-oshi-starter |
| 聚合子模块 utils-support-metrics-starter | 支持 | 构建清单 modules/workspaces：utils-support-metrics-starter |
| 聚合子模块 utils-support-serialize-starter | 支持 | 构建清单 modules/workspaces：utils-support-serialize-starter |
| 聚合子模块 utils-support-fory-starter | 支持 | 构建清单 modules/workspaces：utils-support-fory-starter |
| 聚合子模块 utils-support-protobuf-starter | 支持 | 构建清单 modules/workspaces：utils-support-protobuf-starter |
| 聚合子模块 utils-support-gson-starter | 支持 | 构建清单 modules/workspaces：utils-support-gson-starter |
| 聚合子模块 utils-support-fastjson-starter | 支持 | 构建清单 modules/workspaces：utils-support-fastjson-starter |
| 聚合子模块 utils-support-mock-starter | 支持 | 构建清单 modules/workspaces：utils-support-mock-starter |
| 聚合子模块 utils-support-otp-starter | 支持 | 构建清单 modules/workspaces：utils-support-otp-starter |
| 聚合子模块 utils-support-date-starter | 支持 | 构建清单 modules/workspaces：utils-support-date-starter |
| 聚合子模块 utils-support-tika-starter | 支持 | 构建清单 modules/workspaces：utils-support-tika-starter |
| 聚合子模块 utils-support-video-processor-starter | 支持 | 构建清单 modules/workspaces：utils-support-video-processor-starter |
| 聚合子模块 utils-support-tinypinyin-starter | 支持 | 构建清单 modules/workspaces：utils-support-tinypinyin-starter |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| 无 | - | - | utils-support-extra-parent | 不支持 | 扫描依据：META-INF/extensions 索引 0 条、@Spi 命中 0 处（无 @Spi 登记）、ServiceProvider.of 命中 0 处；本模块无 SPI 提供与消费 |

## 4. 任务：已完成

- ~~接纳能力归位模块（groovy / json）~~（2026-12-17，证据：登记进 `<modules>` 且 `mvn -o -q compile` EXIT=0；json 不再继承 filesystem-parent 的 native profile）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~收纳 utils-support-affinity-starter（自 core-parent 迁入，坐标不变）~~（2026-12-15，证据：extra-parent `pom.xml` 新增 `<module>utils-support-affinity-starter</module>`；新路径 `mvn -o clean test` BUILD SUCCESS（`OpenHftThreadAffinityPortalTest` 4/4）；根 `mvn -o validate` BUILD SUCCESS）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：未识别到显式入口类（见 §2 扫描范围）
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 0 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）；2026-12-15 收纳 `utils-support-affinity-starter`（CPU 亲和实现，`ThreadAffinityProvider` SPI 别名 `openhft`，三方 OpenHFT/JNA），本父模块现有 24 个叶子模块
