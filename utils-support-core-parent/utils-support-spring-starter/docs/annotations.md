# 自定义注解说明

> 本文件由 `ops/gen-annotation-docs.ps1` 生成，列出本模块 `src/main/java` 下声明的自定义注解。
> 语义、默认值与约束以源码 javadoc 为准；修改注解后请重新生成。

| 注解 | 包 | Target | Retention | 说明 | 源码 |
| --- | --- | --- | --- | --- | --- |
| @Collapsible | com.chua.spring.support.annotation | @Target(ElementType.METHOD) | @Retention(RetentionPolicy.RUNTIME) | 请求折叠注解，标注在需要聚合的方法上。 | src/main/java/com/chua/spring/support/annotation/Collapsible.java |
| @ConditionalOnMissingBeanDefinition | com.chua.spring.support.configuration | @Target({ElementType.TYPE, ElementType.METHOD}) | @Retention(RetentionPolicy.RUNTIME) | 当指定名称的 Bean 定义已存在时跳过注册。 | src/main/java/com/chua/spring/support/configuration/ConditionalOnMissingBeanDefinition.java |
