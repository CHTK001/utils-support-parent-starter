模块：utils-support-filesystem-parent｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-filesystem-parent｜构建：pom.xml｜最后更新：2026-12-17

## 1. 模块说明

- 一句话定位：文件系统父模块，提供系统日志检索等功能（utils-support-filesystem-parent，utils-support-parent-starter/utils-support-filesystem-parent）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：无 Spring 装配入口（纯库；依据：无 AutoConfiguration.imports、无 @SpringBootApplication）
- 协作契约：提供 SPI：无；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 聚合子模块 utils-support-tika-starter | 支持 | 构建清单 modules/workspaces：utils-support-tika-starter |
| 聚合子模块 utils-support-minio-starter | 支持 | 构建清单 modules/workspaces：utils-support-minio-starter（2026-12-17 由 middleware 迁入） |
| 聚合子模块 utils-support-s3-starter | 支持 | 构建清单 modules/workspaces：utils-support-s3-starter（2026-12-17 由 middleware 迁入） |
| 聚合子模块 utils-support-email-starter | 支持 | 构建清单 modules/workspaces：utils-support-email-starter |
| 聚合子模块 utils-support-pdf-starter | 支持 | 构建清单 modules/workspaces：utils-support-pdf-starter |
| 聚合子模块 utils-support-word-starter | 支持 | 构建清单 modules/workspaces：utils-support-word-starter |
| 聚合子模块 utils-support-dbf-starter | 支持 | 构建清单 modules/workspaces：utils-support-dbf-starter |
| 聚合子模块 utils-support-excel-starter | 支持 | 构建清单 modules/workspaces：utils-support-excel-starter |
| 聚合子模块 utils-support-aspose-starter | 支持 | 构建清单 modules/workspaces：utils-support-aspose-starter |
| 聚合子模块 utils-support-libreoffice-starter | 支持 | 构建清单 modules/workspaces：utils-support-libreoffice-starter |
| 聚合子模块 utils-support-onlyoffice-starter | 支持 | 构建清单 modules/workspaces：utils-support-onlyoffice-starter |
| 聚合子模块 utils-support-ibd-starter | 支持 | 构建清单 modules/workspaces：utils-support-ibd-starter |
| 聚合子模块 utils-support-html-starter | 支持 | 构建清单 modules/workspaces：utils-support-html-starter |
| 聚合子模块 utils-support-image-apng-starter | 支持 | 构建清单 modules/workspaces：utils-support-image-apng-starter |
| 聚合子模块 utils-support-image-starter | 支持 | 构建清单 modules/workspaces：utils-support-image-starter |
| 聚合子模块 utils-support-ofd-starter | 支持 | 构建清单 modules/workspaces：utils-support-ofd-starter |
| 聚合子模块 utils-support-zxing-starter | 支持 | 构建清单 modules/workspaces：utils-support-zxing-starter |
| 聚合子模块 utils-support-ffmpeg-starter | 支持 | 构建清单 modules/workspaces：utils-support-ffmpeg-starter |
| 聚合子模块 utils-support-ffmpeg-javacv-starter | 支持 | 构建清单 modules/workspaces：utils-support-ffmpeg-javacv-starter |
| 聚合子模块 utils-support-ffmpeg-rust-starter | 支持 | 构建清单 modules/workspaces：utils-support-ffmpeg-rust-starter |
| 聚合子模块 utils-support-groovy-starter | 支持 | 构建清单 modules/workspaces：utils-support-groovy-starter |
| 聚合子模块 utils-support-pandoc-starter | 支持 | 构建清单 modules/workspaces：utils-support-pandoc-starter |
| 聚合子模块 utils-support-json-starter | 支持 | 构建清单 modules/workspaces：utils-support-json-starter |
| 聚合子模块 utils-support-filesearch-starter | 支持 | 构建清单 modules/workspaces：utils-support-filesearch-starter |
| 聚合子模块 utils-support-filestorage-starter | 支持 | 构建清单 modules/workspaces：utils-support-filestorage-starter |
| 聚合子模块 utils-support-cad-starter | 支持 | 构建清单 modules/workspaces：utils-support-cad-starter |
| 聚合子模块 utils-support-log-starter | 支持 | 构建清单 modules/workspaces：utils-support-log-starter |
| 聚合子模块 utils-support-hprof-starter | 支持 | 构建清单 modules/workspaces：utils-support-hprof-starter |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| 无 | - | - | utils-support-filesystem-parent | 不支持 | 扫描依据：META-INF/extensions 索引 0 条、@Spi 命中 0 处（无 @Spi 登记）、ServiceProvider.of 命中 0 处；本模块无 SPI 提供与消费 |

## 4. 任务：已完成

- ~~删除 utils-support-wechat-restore-starter~~（2026-12-17，证据：模块目录与 `<modules>` 行删除、README/根索引同步；`mvn -o -q validate` EXIT=0）

- ~~迁出能力错位模块（email / groovy / json / hprof）~~（2026-12-17，证据：分别迁入 cloud / extra / extra / runtime；`mvn -o -q validate` EXIT=0；README 表格与根索引行数同步）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：未识别到显式入口类（见 §2 扫描范围）
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 0 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
