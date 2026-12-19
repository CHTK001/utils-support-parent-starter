# utils-support-spring-starter · Spring Bean 清单

> 从 `@Configuration` / `@AutoConfiguration` 类中的 `@Bean` 方法自动抽取（2026-12-18）。条件装配的生效判断以宿主环境为准。

| Bean 名称 | 返回类型 | 声明类 | 条件 | 位置 |
| --- | --- | --- | --- | --- |
| `distributedLockIntercept` | `DistributedLockIntercept` | UtilsSpringConfiguration | `@ConditionalOnMissingBeanDefinition({"distributedLockIntercept", "distributedLockAdvisor"})` | utils-support-core-parent/utils-support-spring-starter/src/main/java/com/chua/spring/support/configuration/UtilsSpringConfiguration.java:33 |
| `distributedLockAdvisor` | `DistributedLockAdvisor` | UtilsSpringConfiguration | `@ConditionalOnMissingBeanDefinition({"distributedLockIntercept", "distributedLockAdvisor"})` | utils-support-core-parent/utils-support-spring-starter/src/main/java/com/chua/spring/support/configuration/UtilsSpringConfiguration.java:45 |
| `collapsibleIntercept` | `CollapsibleIntercept` | UtilsSpringConfiguration | `@ConditionalOnMissingBeanDefinition({"collapsibleIntercept", "collapsibleAdvisor"})` | utils-support-core-parent/utils-support-spring-starter/src/main/java/com/chua/spring/support/configuration/UtilsSpringConfiguration.java:56 |
| `collapsibleAdvisor` | `CollapsibleAdvisor` | UtilsSpringConfiguration | `@ConditionalOnMissingBeanDefinition({"collapsibleIntercept", "collapsibleAdvisor"})` | utils-support-core-parent/utils-support-spring-starter/src/main/java/com/chua/spring/support/configuration/UtilsSpringConfiguration.java:68 |
| `conversionService` | `ConversionService` | DateConvertConfiguration | — | utils-support-core-parent/utils-support-spring-starter/src/main/java/com/chua/spring/support/convert/DateConvertConfiguration.java:70 |

共 **5** 个 `@Bean`。宿主可用 `ApplicationContext#getBeanNamesForType` 复核实际装配结果。
