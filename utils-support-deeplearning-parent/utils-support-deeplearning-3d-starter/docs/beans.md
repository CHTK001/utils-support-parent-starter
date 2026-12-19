# utils-support-deeplearning-3d-starter · Spring Bean 清单

> 从 `@Configuration` / `@AutoConfiguration` 类中的 `@Bean` 方法自动抽取（2026-12-18）。条件装配的生效判断以宿主环境为准。

| Bean 名称 | 返回类型 | 声明类 | 条件 | 位置 |
| --- | --- | --- | --- | --- |
| `textTo3DGenerator` | `TextTo3DGenerator` | GenerationApiModel3DGenerator | `@ConditionalOnProperty(prefix = "chua.deeplearning.core", name = "text-to-3d-enable", havingValue = "true",` | utils-support-deeplearning-parent/utils-support-deeplearning-3d-starter/src/main/java/com/chua/deeplearning/support/spring/config/GenerationApiModel3DGenerator.java:34 |
| `imageTo3DGenerator` | `ImageTo3DGenerator` | GenerationApiModel3DGenerator | `@ConditionalOnProperty(prefix = "chua.deeplearning.core", name = "image-to-3d-enable", havingValue = "true",` | utils-support-deeplearning-parent/utils-support-deeplearning-3d-starter/src/main/java/com/chua/deeplearning/support/spring/config/GenerationApiModel3DGenerator.java:52 |
| `sketchTo3DGenerator` | `SketchTo3DGenerator` | GenerationApiModel3DGenerator | `@ConditionalOnProperty(prefix = "chua.deeplearning.core", name = "sketch-to-3d-enable", havingValue = "true",` | utils-support-deeplearning-parent/utils-support-deeplearning-3d-starter/src/main/java/com/chua/deeplearning/support/spring/config/GenerationApiModel3DGenerator.java:70 |
| `model3DGenerator` | `Model3DGenerator` | GenerationApiModel3DGenerator | `@ConditionalOnProperty(prefix = "chua.deeplearning.core", name = "generator-enable", havingValue = "true",` | utils-support-deeplearning-parent/utils-support-deeplearning-3d-starter/src/main/java/com/chua/deeplearning/support/spring/config/GenerationApiModel3DGenerator.java:88 |
| `model3DStylizer` | `Model3DStylizer` | GenerationApiModel3DGenerator | `@ConditionalOnProperty(prefix = "chua.deeplearning.core", name = "stylizer-enable", havingValue = "true",` | utils-support-deeplearning-parent/utils-support-deeplearning-3d-starter/src/main/java/com/chua/deeplearning/support/spring/config/GenerationApiModel3DGenerator.java:106 |

共 **5** 个 `@Bean`。宿主可用 `ApplicationContext#getBeanNamesForType` 复核实际装配结果。
