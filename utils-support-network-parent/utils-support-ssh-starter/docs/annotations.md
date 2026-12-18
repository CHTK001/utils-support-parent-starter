# 自定义注解说明

> 本文件由 `ops/gen-annotation-docs.ps1` 生成，列出本模块 `src/main/java` 下声明的自定义注解。
> 语义、默认值与约束以源码 javadoc 为准；修改注解后请重新生成。

| 注解 | 包 | Target | Retention | 说明 | 源码 |
| --- | --- | --- | --- | --- | --- |
| @ShellMethod | com.chua.ssh.support.annotations | @Target({ElementType.METHOD, ElementType.TYPE}) | @Retention(RetentionPolicy.RUNTIME) | Shell 方法注解，用于声明式 SSH Shell 命令。 | src/main/java/com/chua/ssh/support/annotations/ShellMethod.java |
