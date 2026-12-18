# 自定义注解说明

> 本文件由 `ops/gen-annotation-docs.ps1` 生成，列出本模块 `src/main/java` 下声明的自定义注解。
> 语义、默认值与约束以源码 javadoc 为准；修改注解后请重新生成。

| 注解 | 包 | Target | Retention | 说明 | 源码 |
| --- | --- | --- | --- | --- | --- |
| @MigrationPlugin | com.chua.parquet.support.migration | @Target(ElementType.TYPE) | @Retention(RetentionPolicy.RUNTIME) | 标注一个数据迁移插件：声明插件的名称（迁移方向）与执行顺序。 | src/main/java/com/chua/parquet/support/migration/MigrationPlugin.java |
