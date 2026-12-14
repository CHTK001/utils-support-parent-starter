模块：utils-support-spring-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-core-parent/utils-support-spring-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：Utils Support Spring Starter - Spring 框架集成模块

        提供 Spring 环境下的工具支持。
        - Spring 环境配置注入（SpringBeanUtils / ApplicationContextInitializer）
        - 日期时间 ConversionService / Formatter 配置
        - Spring MVC 地址解析 SPI
        - Request/Response 工具（utils-support-spring-starter，utils-support-parent-starter/utils-support-core-parent/utils-support-spring-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 10 个接口、17 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.expression.ExpressionResolver、com.chua.common.support.network.server.parser.ServerHandlerAnnotationParser、com.chua.common.support.objects.environment.ConfigSourceProvider、com.chua.common.support.objects.inject.BeanDefinitionConfigInjector、com.chua.common.support.objects.inject.BeanDefinitionMethodInjector、com.chua.common.support.objects.inject.BeanDefinitionServiceInjector、com.chua.common.support.objects.register.BeanDefinitionRegister、com.chua.common.support.objects.resolver.BeanConstructorResolver 等 9 项；消费 SPI：com.chua.common.support.concurrent.collapse.CollapseExecutorFactory
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.expression.ExpressionResolver（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.expression.ExpressionResolver 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.network.server.parser.ServerHandlerAnnotationParser（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.server.parser.ServerHandlerAnnotationParser 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.objects.environment.ConfigSourceProvider（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.objects.environment.ConfigSourceProvider 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.objects.inject.BeanDefinitionConfigInjector（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.objects.inject.BeanDefinitionConfigInjector 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.objects.inject.BeanDefinitionMethodInjector（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.objects.inject.BeanDefinitionMethodInjector 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.objects.inject.BeanDefinitionServiceInjector（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.objects.inject.BeanDefinitionServiceInjector 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.objects.register.BeanDefinitionRegister（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.objects.register.BeanDefinitionRegister 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.objects.resolver.BeanConstructorResolver（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.objects.resolver.BeanConstructorResolver 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.proxy.annotation.MethodAnnotationIntercept（8 个实现） | 支持 | META-INF/extensions/com.chua.common.support.proxy.annotation.MethodAnnotationIntercept 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.expression.ExpressionResolver | spel | com.chua.spring.support.expression.SpelExpressionResolver | utils-support-spring-starter | 支持 | META-INF/extensions/com.chua.common.support.expression.ExpressionResolver 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.server.parser.ServerHandlerAnnotationParser | spring | com.chua.spring.support.network.SpringServerHandlerAnnotationParser | utils-support-spring-starter | 支持 | META-INF/extensions/com.chua.common.support.network.server.parser.ServerHandlerAnnotationParser 索引登记；本模块源码含实现类 |
| com.chua.common.support.objects.environment.ConfigSourceProvider | spring | com.chua.spring.support.objects.environment.SpringConfigSourceProvider | utils-support-spring-starter | 支持 | META-INF/extensions/com.chua.common.support.objects.environment.ConfigSourceProvider 索引登记；本模块源码含实现类 |
| com.chua.common.support.objects.inject.BeanDefinitionConfigInjector | spring | com.chua.spring.support.objects.inject.impl.SpringBeanDefinitionConfigInjector | utils-support-spring-starter | 支持 | META-INF/extensions/com.chua.common.support.objects.inject.BeanDefinitionConfigInjector 索引登记；本模块源码含实现类 |
| com.chua.common.support.objects.inject.BeanDefinitionMethodInjector | spring | com.chua.spring.support.objects.inject.impl.SpringBeanDefinitionMethodInjector | utils-support-spring-starter | 支持 | META-INF/extensions/com.chua.common.support.objects.inject.BeanDefinitionMethodInjector 索引登记；本模块源码含实现类 |
| com.chua.common.support.objects.inject.BeanDefinitionServiceInjector | spring | com.chua.spring.support.objects.inject.impl.SpringBeanDefinitionServiceInjector | utils-support-spring-starter | 支持 | META-INF/extensions/com.chua.common.support.objects.inject.BeanDefinitionServiceInjector 索引登记；本模块源码含实现类 |
| com.chua.common.support.objects.register.BeanDefinitionRegister | spring | com.chua.spring.support.objects.register.impl.SpringBeanDefinitionRegister | utils-support-spring-starter | 支持 | META-INF/extensions/com.chua.common.support.objects.register.BeanDefinitionRegister 索引登记；本模块源码含实现类 |
| com.chua.common.support.objects.resolver.BeanConstructorResolver | spring | com.chua.spring.support.objects.resolver.impl.SpringBeanConstructorResolver | utils-support-spring-starter | 支持 | META-INF/extensions/com.chua.common.support.objects.resolver.BeanConstructorResolver 索引登记；本模块源码含实现类 |
| com.chua.common.support.proxy.annotation.MethodAnnotationIntercept | com.chua.common.support.concurrent.bulkhead.annotation.Bulkhead | com.chua.spring.support.proxy.intercept.BulkheadIntercept | utils-support-spring-starter | 支持 | META-INF/extensions/com.chua.common.support.proxy.annotation.MethodAnnotationIntercept 索引登记；本模块源码含实现类 |
| com.chua.common.support.proxy.annotation.MethodAnnotationIntercept | org.springframework.cache.annotation.Cacheable | com.chua.spring.support.proxy.intercept.CacheableIntercept | utils-support-spring-starter | 支持 | META-INF/extensions/com.chua.common.support.proxy.annotation.MethodAnnotationIntercept 索引登记；本模块源码含实现类 |
| com.chua.common.support.proxy.annotation.MethodAnnotationIntercept | com.chua.common.support.concurrent.circuitbreaker.annotation.CircuitBreaker | com.chua.spring.support.proxy.intercept.CircuitBreakerIntercept | utils-support-spring-starter | 支持 | META-INF/extensions/com.chua.common.support.proxy.annotation.MethodAnnotationIntercept 索引登记；本模块源码含实现类 |
| com.chua.common.support.proxy.annotation.MethodAnnotationIntercept | com.chua.spring.support.annotation.Collapsible | com.chua.spring.support.proxy.intercept.CollapsibleIntercept | utils-support-spring-starter | 支持 | META-INF/extensions/com.chua.common.support.proxy.annotation.MethodAnnotationIntercept 索引登记；本模块源码含实现类 |
| com.chua.common.support.proxy.annotation.MethodAnnotationIntercept | com.chua.common.support.concurrent.lock.annotation.DistributedLock | com.chua.spring.support.proxy.intercept.DistributedLockIntercept | utils-support-spring-starter | 支持 | META-INF/extensions/com.chua.common.support.proxy.annotation.MethodAnnotationIntercept 索引登记；本模块源码含实现类 |
| com.chua.common.support.proxy.annotation.MethodAnnotationIntercept | com.chua.common.support.concurrent.rate.annotation.RateLimiter | com.chua.spring.support.proxy.intercept.RateLimiterIntercept | utils-support-spring-starter | 支持 | META-INF/extensions/com.chua.common.support.proxy.annotation.MethodAnnotationIntercept 索引登记；本模块源码含实现类 |
| com.chua.common.support.proxy.annotation.MethodAnnotationIntercept | com.chua.common.support.concurrent.timeout.annotation.Timeout | com.chua.spring.support.proxy.intercept.TimeoutIntercept | utils-support-spring-starter | 支持 | META-INF/extensions/com.chua.common.support.proxy.annotation.MethodAnnotationIntercept 索引登记；本模块源码含实现类 |
| com.chua.common.support.proxy.annotation.MethodAnnotationIntercept | org.springframework.transaction.annotation.Transactional | com.chua.spring.support.proxy.intercept.TransactionalIntercept | utils-support-spring-starter | 支持 | META-INF/extensions/com.chua.common.support.proxy.annotation.MethodAnnotationIntercept 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.placeholder.PlaceholderResolver | spel | com.chua.spring.support.lang.placeholder.SpelPlaceholderResolver | utils-support-spring-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.placeholder.PlaceholderResolver 索引登记；委托 ExpressionResolvers 链（SpelExpressionResolver）；真实 SpEL 求值未实测 |
| com.chua.common.support.concurrent.collapse.CollapseExecutorFactory | - | -（消费） | utils-support-spring-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-spring-starter/src/main/java/com/chua/spring/support/proxy/intercept/CollapsibleIntercept.java |

## 4. 任务：已完成

- ~~Environment 占位符统一门户的 SpEL 落点（SpelPlaceholderResolver 收敛为委托 ExpressionResolvers 链，登记 PlaceholderResolver 索引 spel=com.chua.spring.support.lang.placeholder.SpelPlaceholderResolver）~~（2026-12-14，证据：spring-starter mvn -o compile BUILD SUCCESS；common EnvironmentPlaceholderPortalTest 7/7（独立无 Spring 路径）；真实 SpEL 求值未实测）
- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 真实 SpEL 求值实测（2026-12-14 开始；spring-starter 补门户测试：真 `AnnotationConfigApplicationContext` + `@beanName` 引用 + `SpelPlaceholderResolver` 委托链 + `EnvironmentPlaceholderResolver` 在 Spring 类路径下求值，结论回写 §3/§7）

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：SpelExpressionResolver、SpringBeanDefinitionConfigInjector、SpringBeanDefinitionMethodInjector、SpringBeanDefinitionServiceInjector、SpringConfigSourceProvider、SpringServerHandlerAnnotationParser
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 2 个内部模块。占位符：`SpelPlaceholderResolver` 不持引擎，委托 common `ExpressionResolvers` 链（`spel` = `SpelExpressionResolver`）；`PlaceholderResolver` 索引已登记 `spel` 一行
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
