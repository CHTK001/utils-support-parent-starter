模块：utils-support-filestorage-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-filesystem-parent/utils-support-filestorage-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：文件存储基础模块，提供文件存储服务器过滤器、配置及 SPI 扩展（utils-support-filestorage-starter，utils-support-parent-starter/utils-support-filesystem-parent/utils-support-filestorage-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 5 个接口、41 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.network.server.filter.ServerFilter、com.chua.common.support.storage.FileStorage、com.chua.filestorage.support.preview.FileStoragePreviewProvider、com.chua.filestorage.support.spi.FileStorageFileSetting、com.chua.filestorage.support.spi.FileStorageFilterSetting；消费 SPI：com.chua.common.support.file.converter.ImageOperation、com.chua.filestorage.support.preview.FileStoragePreviewProvider、com.chua.filestorage.support.spi.FileStorageFileSetting、com.chua.filestorage.support.spi.FileStorageFilterSetting
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.network.server.filter.ServerFilter（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.storage.FileStorage（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.storage.FileStorage 索引（实现明细见 §3） |
| SPI 实现组 com.chua.filestorage.support.preview.FileStoragePreviewProvider（37 个实现） | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引（实现明细见 §3） |
| SPI 实现组 com.chua.filestorage.support.spi.FileStorageFileSetting（1 个实现） | 支持 | META-INF/extensions/com.chua.filestorage.support.spi.FileStorageFileSetting 索引（实现明细见 §3） |
| SPI 实现组 com.chua.filestorage.support.spi.FileStorageFilterSetting（1 个实现） | 支持 | META-INF/extensions/com.chua.filestorage.support.spi.FileStorageFilterSetting 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.network.server.filter.ServerFilter | file_viewer | com.chua.filestorage.support.preview.FileViewerStaticServerFilter | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.storage.FileStorage | lanzou | com.chua.filestorage.support.storage.lanzou.LanzouFileStorage | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.common.support.storage.FileStorage 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-archive | com.chua.filestorage.support.preview.provider.ArchivePreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-avro | com.chua.filestorage.support.preview.provider.AvroPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-blender | com.chua.filestorage.support.preview.provider.BlenderPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-cad | com.chua.filestorage.support.preview.provider.CadPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-calendar | com.chua.filestorage.support.preview.provider.CalendarPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-class | com.chua.filestorage.support.preview.provider.ClassPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-code | com.chua.filestorage.support.preview.provider.CodePreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-csv | com.chua.filestorage.support.preview.provider.CsvPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-djvu | com.chua.filestorage.support.preview.provider.DjvuPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-email | com.chua.filestorage.support.preview.provider.EmailPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-epub | com.chua.filestorage.support.preview.provider.EpubPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-fbx | com.chua.filestorage.support.preview.provider.FbxPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-font | com.chua.filestorage.support.preview.provider.FontPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-heic | com.chua.filestorage.support.preview.provider.HeicPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-html | com.chua.filestorage.support.preview.provider.HtmlPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-iwork | com.chua.filestorage.support.preview.provider.IworkPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-jupyter | com.chua.filestorage.support.preview.provider.JupyterPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-markdown | com.chua.filestorage.support.preview.provider.MarkdownPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-mobi | com.chua.filestorage.support.preview.provider.MobiPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-poi-old | com.chua.filestorage.support.preview.provider.OldOfficePreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-opendocument | com.chua.filestorage.support.preview.provider.OpenDocumentPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-parquet | com.chua.filestorage.support.preview.provider.ParquetPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-pdf | com.chua.filestorage.support.preview.provider.PdfViewerPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-psd | com.chua.filestorage.support.preview.provider.PsdPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-raw | com.chua.filestorage.support.preview.provider.RawPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-rtf | com.chua.filestorage.support.preview.provider.RtfPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-shapefile | com.chua.filestorage.support.preview.provider.ShapefilePreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-sqlite | com.chua.filestorage.support.preview.provider.SqlitePreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-svg | com.chua.filestorage.support.preview.provider.SvgPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-text | com.chua.filestorage.support.preview.provider.TextPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-3d | com.chua.filestorage.support.preview.provider.ThreeModelPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-tiff | com.chua.filestorage.support.preview.provider.TiffPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-univer | com.chua.filestorage.support.preview.provider.UniverPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-vcard | com.chua.filestorage.support.preview.provider.VCardPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-visio | com.chua.filestorage.support.preview.provider.VisioPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-xmind | com.chua.filestorage.support.preview.provider.XMindPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | preview-xps | com.chua.filestorage.support.preview.provider.XpsPreviewProvider | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.spi.FileStorageFileSetting | jdk | com.chua.filestorage.support.spi.JdkFileStorageFileSetting | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.spi.FileStorageFileSetting 索引登记；本模块源码含实现类 |
| com.chua.filestorage.support.spi.FileStorageFilterSetting | jdk | com.chua.filestorage.support.spi.JdkFileStorageFilterSetting | utils-support-filestorage-starter | 支持 | META-INF/extensions/com.chua.filestorage.support.spi.FileStorageFilterSetting 索引登记；本模块源码含实现类 |
| com.chua.common.support.file.converter.ImageOperation | - | -（消费） | utils-support-filestorage-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-filesystem-parent/utils-support-filestorage-starter/src/main/java/com/chua/filestorage/support/filter/AbstractFileStorageServerFilter.java |
| com.chua.filestorage.support.preview.FileStoragePreviewProvider | - | -（消费） | utils-support-filestorage-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-filesystem-parent/utils-support-filestorage-starter/src/main/java/com/chua/filestorage/support/filter/FileStorageViewServerFilter.java、utils-support-parent-starter/utils-support-filesystem-parent/utils-support-filestorage-starter/src/main/java/com/chua/filestorage/support/filter/FileStorageViewServerFilter.java |
| com.chua.filestorage.support.spi.FileStorageFileSetting | - | -（消费） | utils-support-filestorage-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-filesystem-parent/utils-support-filestorage-starter/src/main/java/com/chua/filestorage/support/filter/AbstractFileStorageServerFilter.java |
| com.chua.filestorage.support.spi.FileStorageFilterSetting | - | -（消费） | utils-support-filestorage-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-filesystem-parent/utils-support-filestorage-starter/src/main/java/com/chua/filestorage/support/filter/AbstractFileStorageServerFilter.java |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：CodePreviewProvider、CsvPreviewProvider、FileViewerStaticServerFilter、LanzouFileStorage、MarkdownPreviewProvider、PdfViewerPreviewProvider
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 2 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
