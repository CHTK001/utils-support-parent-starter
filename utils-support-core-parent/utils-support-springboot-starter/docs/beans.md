# utils-support-springboot-starter · Spring Bean 清单

> 从 `@Configuration` / `@AutoConfiguration` 类中的 `@Bean` 方法自动抽取（2026-12-18）。条件装配的生效判断以宿主环境为准。

| Bean 名称 | 返回类型 | 声明类 | 条件 | 位置 |
| --- | --- | --- | --- | --- |
| `circuitBreakerProvider` | `CircuitBreakerProvider` | CircuitBreakerAutoConfiguration | — | utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/CircuitBreakerAutoConfiguration.java:27 |
| `circuitBreakerIntercept` | `CircuitBreakerIntercept` | CircuitBreakerAutoConfiguration | — | utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/CircuitBreakerAutoConfiguration.java:38 |
| `circuitBreakerAdvisor` | `CircuitBreakerAdvisor` | CircuitBreakerAutoConfiguration | — | utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/CircuitBreakerAutoConfiguration.java:50 |
| `collapsibleIntercept` | `CollapsibleIntercept` | CollapseAutoConfiguration | — | utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/CollapseAutoConfiguration.java:40 |
| `collapsibleAdvisor` | `CollapsibleAdvisor` | CollapseAutoConfiguration | — | utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/CollapseAutoConfiguration.java:65 |
| `memoryDispatcherProvider` | `DispatcherProvider` | DispatcherAutoConfiguration | — | utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/DispatcherAutoConfiguration.java:25 |
| `lockProvider` | `LockProvider` | LockAutoConfiguration | — | utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/LockAutoConfiguration.java:41 |
| `distributedLockIntercept` | `DistributedLockIntercept` | LockAutoConfiguration | — | utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/LockAutoConfiguration.java:57 |
| `distributedLockAdvisor` | `DistributedLockAdvisor` | LockAutoConfiguration | — | utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/LockAutoConfiguration.java:69 |
| `rateLimiterProvider` | `RateLimiterProvider` | RateLimiterAutoConfiguration | — | utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/RateLimiterAutoConfiguration.java:37 |
| `rateLimiterIntercept` | `RateLimiterIntercept` | RateLimiterAutoConfiguration | — | utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/RateLimiterAutoConfiguration.java:57 |
| `rateLimiterAdvisor` | `RateLimiterAdvisor` | RateLimiterAutoConfiguration | — | utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/RateLimiterAutoConfiguration.java:69 |
| `applicationAwareApplicationContextInitializer` | `ApplicationAwareApplicationContextInitializer` | UtilsSpringBootAutoConfiguration | — | utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/UtilsSpringBootAutoConfiguration.java:33 |
| `bulkheadIntercept` | `BulkheadIntercept` | UtilsSpringBootAutoConfiguration | — | utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/UtilsSpringBootAutoConfiguration.java:46 |
| `timeoutIntercept` | `TimeoutIntercept` | UtilsSpringBootAutoConfiguration | — | utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/UtilsSpringBootAutoConfiguration.java:57 |
| `bulkheadAdvisor` | `BulkheadAdvisor` | UtilsSpringBootAutoConfiguration | — | utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/UtilsSpringBootAutoConfiguration.java:69 |
| `timeoutAdvisor` | `TimeoutAdvisor` | UtilsSpringBootAutoConfiguration | — | utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/UtilsSpringBootAutoConfiguration.java:81 |
| `springBootObjectContext` | `SpringBootObjectContext` | ObjectContextAutoConfiguration | — | utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/context/ObjectContextAutoConfiguration.java:53 |

共 **18** 个 `@Bean`。宿主可用 `ApplicationContext#getBeanNamesForType` 复核实际装配结果。
