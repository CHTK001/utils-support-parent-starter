# 自定义注解说明

> 本文件由 `ops/gen-annotation-docs.ps1` 生成，列出本模块 `src/main/java` 下声明的自定义注解。
> 语义、默认值与约束以源码 javadoc 为准；修改注解后请重新生成。

| 注解 | 包 | Target | Retention | 说明 | 源码 |
| --- | --- | --- | --- | --- | --- |
| @AutoClose | com.chua.ast.support.annotation | @Target(ElementType.PARAMETER) | @Retention(RetentionPolicy.SOURCE) | 自动关闭资源注解，编译期自动为实现了 auto关闭 的参数插入 尝试-最终 关闭代码 | src/main/java/com/chua/ast/support/annotation/AutoClose.java |
| @AutoSpi | com.chua.ast.support.annotation | @Target(ElementType.TYPE) | @Retention(RetentionPolicy.SOURCE) | SPI 扩展自动注册注解，编译期自动生成 {@code META-INF/extensions/} 索引文件 | src/main/java/com/chua/ast/support/annotation/AutoSpi.java |
| @CleanNull | com.chua.ast.support.annotation | @Target({ElementType.PARAMETER, ElementType.METHOD}) | @Retention(RetentionPolicy.SOURCE) | 清洗空值注解，编译期自动将污染字符串转为 空/0 | src/main/java/com/chua/ast/support/annotation/CleanNull.java |
| @DefaultValue | com.chua.ast.support.annotation | @Target(ElementType.PARAMETER) | @Retention(RetentionPolicy.SOURCE) | - | src/main/java/com/chua/ast/support/annotation/DefaultValue.java |
| @PadTruncate | com.chua.ast.support.annotation | @Target(ElementType.PARAMETER) | @Retention(RetentionPolicy.SOURCE) | 填充和截断注解，编译期自动插入字符串填充和截断代码 | src/main/java/com/chua/ast/support/annotation/PadTruncate.java |
| @Retry | com.chua.ast.support.annotation | @Target(ElementType.METHOD) | @Retention(RetentionPolicy.SOURCE) | 重试注解，编译期自动插入重试逻辑 | src/main/java/com/chua/ast/support/annotation/Retry.java |
| @Timed | com.chua.ast.support.annotation | - | - | - | src/main/java/com/chua/ast/support/annotation/Timed.java |
| @Trace | com.chua.ast.support.annotation | @Target(ElementType.METHOD) | @Retention(RetentionPolicy.SOURCE) | 方法链路追踪注解，编译期自动插入 追踪id 管理和耗时日志 | src/main/java/com/chua/ast/support/annotation/Trace.java |
| @Trim | com.chua.ast.support.annotation | @Target(ElementType.PARAMETER) | @Retention(RetentionPolicy.SOURCE) | 参数去除前后空白注解，编译期自动插入 .修剪() 调用 | src/main/java/com/chua/ast/support/annotation/Trim.java |
| @Virtual | com.chua.ast.support.annotation | @Target(ElementType.METHOD) | @Retention(RetentionPolicy.SOURCE) | 虚拟线程注解，标记方法将在虚拟线程中执行 | src/main/java/com/chua/ast/support/annotation/Virtual.java |
