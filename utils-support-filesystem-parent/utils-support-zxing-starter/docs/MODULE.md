模块：utils-support-zxing-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-filesystem-parent/utils-support-zxing-starter｜构建：pom.xml｜最后更新：2026-12-24

## 1. 模块说明

- 一句话定位：utils-support-zxing-starter 模块（utils-support-parent-starter/utils-support-filesystem-parent/utils-support-zxing-starter，pom 构建）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 5 个接口、16 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.lang.qr.AbstractQrCode、com.chua.zxing.support.qr.background.BackgroundResolver、com.chua.zxing.support.qr.draw.AbstractDrawResolver、com.chua.zxing.support.qr.draw.eye.AbstractDrawEyeResolver、com.chua.zxing.support.qr.draw.point.AbstractDrawPointResolver；消费 SPI：com.chua.zxing.support.qr.background.BackgroundResolver、com.chua.zxing.support.qr.background.emptiness.CodeEyeResolver、com.chua.zxing.support.qr.draw.eye.DrawEyeResolver、com.chua.zxing.support.qr.draw.point.DrawPointResolver、com.chua.zxing.support.qr.eye.CodeEyeRender、com.chua.zxing.support.qr.front.FrontResolver、com.chua.zxing.support.qr.logo.LogoResolver、com.chua.zxing.support.qr.point.CodePointRender 等 9 项
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.lang.qr.AbstractQrCode（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.qr.AbstractQrCode 索引（实现明细见 §3） |
| SPI 实现组 com.chua.zxing.support.qr.background.BackgroundResolver（1 个实现） | 支持 | META-INF/extensions/com.chua.zxing.support.qr.background.BackgroundResolver 索引（实现明细见 §3） |
| SPI 实现组 com.chua.zxing.support.qr.draw.AbstractDrawResolver（2 个实现） | 支持 | META-INF/extensions/com.chua.zxing.support.qr.draw.AbstractDrawResolver 索引（实现明细见 §3） |
| SPI 实现组 com.chua.zxing.support.qr.draw.eye.AbstractDrawEyeResolver（6 个实现） | 支持 | META-INF/extensions/com.chua.zxing.support.qr.draw.eye.AbstractDrawEyeResolver 索引（实现明细见 §3） |
| SPI 实现组 com.chua.zxing.support.qr.draw.point.AbstractDrawPointResolver（6 个实现） | 支持 | META-INF/extensions/com.chua.zxing.support.qr.draw.point.AbstractDrawPointResolver 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.lang.qr.AbstractQrCode | zxing | com.chua.zxing.support.qr.DefaultQrCode | utils-support-zxing-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.qr.AbstractQrCode 索引登记；本模块源码含实现类 |
| com.chua.zxing.support.qr.background.BackgroundResolver | PROGRESSIVE | com.chua.zxing.support.qr.background.ProgressiveEmptinessBackgroundResolver | utils-support-zxing-starter | 支持 | META-INF/extensions/com.chua.zxing.support.qr.background.BackgroundResolver 索引登记；本模块源码含实现类 |
| com.chua.zxing.support.qr.draw.AbstractDrawResolver | MINI_RECT | com.chua.zxing.support.qr.draw.DefaultDrawResolver | utils-support-zxing-starter | 支持 | META-INF/extensions/com.chua.zxing.support.qr.draw.AbstractDrawResolver 索引登记；本模块源码含实现类 |
| com.chua.zxing.support.qr.draw.AbstractDrawResolver | IMAGE_V2 | com.chua.zxing.support.qr.draw.ImageDrawResolver | utils-support-zxing-starter | 支持 | META-INF/extensions/com.chua.zxing.support.qr.draw.AbstractDrawResolver 索引登记；本模块源码含实现类 |
| com.chua.zxing.support.qr.draw.eye.AbstractDrawEyeResolver | AIR_BUBBLE | com.chua.zxing.support.qr.draw.eye.AirBubbleDrawEyeResolver | utils-support-zxing-starter | 支持 | META-INF/extensions/com.chua.zxing.support.qr.draw.eye.AbstractDrawEyeResolver 索引登记；本模块源码含实现类 |
| com.chua.zxing.support.qr.draw.eye.AbstractDrawEyeResolver | EYE_SHAPE | com.chua.zxing.support.qr.draw.eye.EyeShapeRectangleDrawEyeResolver | utils-support-zxing-starter | 支持 | META-INF/extensions/com.chua.zxing.support.qr.draw.eye.AbstractDrawEyeResolver 索引登记；本模块源码含实现类 |
| com.chua.zxing.support.qr.draw.eye.AbstractDrawEyeResolver | RECTANGLE | com.chua.zxing.support.qr.draw.eye.RectDrawEyeResolver | utils-support-zxing-starter | 支持 | META-INF/extensions/com.chua.zxing.support.qr.draw.eye.AbstractDrawEyeResolver 索引登记；本模块源码含实现类 |
| com.chua.zxing.support.qr.draw.eye.AbstractDrawEyeResolver | ROUND_RECTANGLE | com.chua.zxing.support.qr.draw.eye.RoundRectangleDrawEyeResolver | utils-support-zxing-starter | 支持 | META-INF/extensions/com.chua.zxing.support.qr.draw.eye.AbstractDrawEyeResolver 索引登记；本模块源码含实现类 |
| com.chua.zxing.support.qr.draw.eye.AbstractDrawEyeResolver | ROUND_RECTANGLE_DOT | com.chua.zxing.support.qr.draw.eye.RoundRectDotDrawEyeResolver | utils-support-zxing-starter | 支持 | META-INF/extensions/com.chua.zxing.support.qr.draw.eye.AbstractDrawEyeResolver 索引登记；本模块源码含实现类 |
| com.chua.zxing.support.qr.draw.eye.AbstractDrawEyeResolver | SINGLE_SIDED_FILLET | com.chua.zxing.support.qr.draw.eye.SingleSidedFilletRectangleDrawEyeResolver | utils-support-zxing-starter | 支持 | META-INF/extensions/com.chua.zxing.support.qr.draw.eye.AbstractDrawEyeResolver 索引登记；本模块源码含实现类 |
| com.chua.zxing.support.qr.draw.point.AbstractDrawPointResolver | CIRCLE | com.chua.zxing.support.qr.draw.point.CircleDrawPointResolver | utils-support-zxing-starter | 支持 | META-INF/extensions/com.chua.zxing.support.qr.draw.point.AbstractDrawPointResolver 索引登记；本模块源码含实现类 |
| com.chua.zxing.support.qr.draw.point.AbstractDrawPointResolver | image | com.chua.zxing.support.qr.draw.point.ImageDrawPointResolver | utils-support-zxing-starter | 支持 | META-INF/extensions/com.chua.zxing.support.qr.draw.point.AbstractDrawPointResolver 索引登记；本模块源码含实现类 |
| com.chua.zxing.support.qr.draw.point.AbstractDrawPointResolver | MINI_RECT | com.chua.zxing.support.qr.draw.point.MiniRectDrawPointResolver | utils-support-zxing-starter | 支持 | META-INF/extensions/com.chua.zxing.support.qr.draw.point.AbstractDrawPointResolver 索引登记；本模块源码含实现类 |
| com.chua.zxing.support.qr.draw.point.AbstractDrawPointResolver | RECTANGLE | com.chua.zxing.support.qr.draw.point.RectDrawPointResolver | utils-support-zxing-starter | 支持 | META-INF/extensions/com.chua.zxing.support.qr.draw.point.AbstractDrawPointResolver 索引登记；本模块源码含实现类 |
| com.chua.zxing.support.qr.draw.point.AbstractDrawPointResolver | ROUND_DOT | com.chua.zxing.support.qr.draw.point.RoundedCircleDrawPointResolver | utils-support-zxing-starter | 支持 | META-INF/extensions/com.chua.zxing.support.qr.draw.point.AbstractDrawPointResolver 索引登记；本模块源码含实现类 |
| com.chua.zxing.support.qr.draw.point.AbstractDrawPointResolver | TEXT | com.chua.zxing.support.qr.draw.point.TxtDrawPointResolver | utils-support-zxing-starter | 支持 | META-INF/extensions/com.chua.zxing.support.qr.draw.point.AbstractDrawPointResolver 索引登记；本模块源码含实现类 |
| com.chua.zxing.support.qr.background.BackgroundResolver | - | -（消费） | utils-support-zxing-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-filesystem-parent/utils-support-zxing-starter/src/main/java/com/chua/zxing/support/qr/DefaultQrCode.java |
| com.chua.zxing.support.qr.background.emptiness.CodeEyeResolver | - | -（消费） | utils-support-zxing-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-filesystem-parent/utils-support-zxing-starter/src/main/java/com/chua/zxing/support/qr/background/EmptinessBackgroundResolver.java |
| com.chua.zxing.support.qr.draw.eye.DrawEyeResolver | - | -（消费） | utils-support-zxing-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-filesystem-parent/utils-support-zxing-starter/src/main/java/com/chua/zxing/support/qr/draw/DefaultDrawResolver.java、utils-support-parent-starter/utils-support-filesystem-parent/utils-support-zxing-starter/src/main/java/com/chua/zxing/support/qr/draw/ImageDrawResolver.java |
| com.chua.zxing.support.qr.draw.point.DrawPointResolver | - | -（消费） | utils-support-zxing-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-filesystem-parent/utils-support-zxing-starter/src/main/java/com/chua/zxing/support/qr/draw/DefaultDrawResolver.java、utils-support-parent-starter/utils-support-filesystem-parent/utils-support-zxing-starter/src/main/java/com/chua/zxing/support/qr/draw/ImageDrawResolver.java |
| com.chua.zxing.support.qr.eye.CodeEyeRender | - | -（消费） | utils-support-zxing-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-filesystem-parent/utils-support-zxing-starter/src/main/java/com/chua/zxing/support/qr/DefaultQrCode.java |
| com.chua.zxing.support.qr.front.FrontResolver | - | -（消费） | utils-support-zxing-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-filesystem-parent/utils-support-zxing-starter/src/main/java/com/chua/zxing/support/qr/DefaultQrCode.java |
| com.chua.zxing.support.qr.logo.LogoResolver | - | -（消费） | utils-support-zxing-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-filesystem-parent/utils-support-zxing-starter/src/main/java/com/chua/zxing/support/qr/DefaultQrCode.java |
| com.chua.zxing.support.qr.point.CodePointRender | - | -（消费） | utils-support-zxing-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-filesystem-parent/utils-support-zxing-starter/src/main/java/com/chua/zxing/support/qr/DefaultQrCode.java |
| com.chua.zxing.support.qr.product.CodeProduct | - | -（消费） | utils-support-zxing-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-filesystem-parent/utils-support-zxing-starter/src/main/java/com/chua/zxing/support/qr/DefaultQrCode.java |

## 4. 任务：已完成

- ~~BackgroundResolverTest 改为 SPI 门户并删除注册空洞用例~~（2026-12-24，证据：`BackgroundResolverTest` 2/2（按别名 `progressive` 经 SPI 取实现，断言合成保持 200×200 尺寸、无背景图回 null 的契约降级）；`mvn -o -f utils-support-parent-starter/pom.xml -pl utils-support-filesystem-parent/utils-support-zxing-starter test -Dtest=BackgroundResolverTest -Dmaven.test.skip=false -DskipTests=false`）
- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：AirBubbleDrawEyeResolver、DefaultDrawResolver、DefaultQrCode、EyeShapeRectangleDrawEyeResolver、ImageDrawResolver、ProgressiveEmptinessBackgroundResolver
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 1 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
