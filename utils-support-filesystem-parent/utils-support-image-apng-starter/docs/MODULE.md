模块：utils-support-image-apng-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-filesystem-parent/utils-support-image-apng-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：APNG 动画图片处理模块，提供 APNG（Animated PNG）格式图片的处理功能。
        主要功能：
        - APNG 解析：解析 APNG 动画图片格式
        - 帧提取：提取 APNG 中的各个动画帧
        - 时间控制：获取和设置帧的显示时间
        - 格式转换：APNG 与其他动画格式的转换
        - 元数据：读取 APNG 的元数据信息
        - 图像处理：对 APNG 进行基本的图像处理
        支持的操作：
        - APNG 文件读取和写入
        - 动画帧的分离和合并
        - 帧延迟时间设置
        - 循环次数控制
        - 透明度处理
        - 颜色空间转换
        适用场景：
        - 动画图片处理
        - Web 动画制作
        - 游戏资源处理
        - 移动应用开发
        - 图像编辑工具
        - 多媒体内容管理（utils-support-image-apng-starter，utils-support-parent-starter/utils-support-filesystem-parent/utils-support-image-apng-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 1 个接口、2 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.file.converter.ConvertFileSystem；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.file.converter.ConvertFileSystem（2 个实现） | 支持 | META-INF/extensions/com.chua.common.support.file.converter.ConvertFileSystem 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.file.converter.ConvertFileSystem | apng2gif | com.chua.apng.support.converter.ApngToGifConvertFileSystem | utils-support-image-apng-starter | 支持 | META-INF/extensions/com.chua.common.support.file.converter.ConvertFileSystem 索引登记；本模块源码含实现类 |
| com.chua.common.support.file.converter.ConvertFileSystem | gif2apng | com.chua.apng.support.converter.GifToApngConvertFileSystem | utils-support-image-apng-starter | 支持 | META-INF/extensions/com.chua.common.support.file.converter.ConvertFileSystem 索引登记；本模块源码含实现类 |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：ApngToGifConvertFileSystem、GifToApngConvertFileSystem
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 1 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
