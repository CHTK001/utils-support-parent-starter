# 自定义注解说明

> 本文件由 `ops/gen-annotation-docs.ps1` 生成，列出本模块 `src/main/java` 下声明的自定义注解。
> 语义、默认值与约束以源码 javadoc 为准；修改注解后请重新生成。

| 注解 | 包 | Target | Retention | 说明 | 源码 |
| --- | --- | --- | --- | --- | --- |
| @OutputDimension | com.chua.deeplearning.support.feature | @Target(ElementType.TYPE) | @Retention(RetentionPolicy.RUNTIME) | 查询当前注册模型的固定输出维度；未声明或不属于特征能力时返回 0。 | src/main/java/com/chua/deeplearning/support/feature/FeatureModelMetadata.java |
