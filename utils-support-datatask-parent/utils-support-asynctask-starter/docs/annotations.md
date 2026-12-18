# 自定义注解说明

> 本文件由 `ops/gen-annotation-docs.ps1` 生成，列出本模块 `src/main/java` 下声明的自定义注解。
> 语义、默认值与约束以源码 javadoc 为准；修改注解后请重新生成。

| 注解 | 包 | Target | Retention | 说明 | 源码 |
| --- | --- | --- | --- | --- | --- |
| @AsyncTaskHandler | com.chua.asynctask.annotation | @Target(ElementType.TYPE) | @Retention(RetentionPolicy.RUNTIME) | 声明一个 Spring Bean 是任务处理器。 | src/main/java/com/chua/asynctask/annotation/AsyncTaskHandler.java |
