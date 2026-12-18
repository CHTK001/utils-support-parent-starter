# 自定义注解说明

> 本文件由 `ops/gen-annotation-docs.ps1` 生成，列出本模块 `src/main/java` 下声明的自定义注解。
> 语义、默认值与约束以源码 javadoc 为准；修改注解后请重新生成。

| 注解 | 包 | Target | Retention | 说明 | 源码 |
| --- | --- | --- | --- | --- | --- |
| @SourceSpi | com.chua.osgi.support.source | @Target(ElementType.TYPE) | @Retention(RetentionPolicy.RUNTIME) | 标记一个源码编译产物为 SPI 扩展点实现。 | src/main/java/com/chua/osgi/support/source/SourceSpi.java |
