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
| com.chua.common.support.lang.placeholder.PlaceholderResolver | spel | com.chua.spring.support.lang.placeholder.SpelPlaceholderResolver | utils-support-spring-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.placeholder.PlaceholderResolver 索引登记；委托 ExpressionResolvers 链（SpelExpressionResolver）；SpelExpressionPortalTest 5/5（真 AnnotationConfigApplicationContext + @beanName 引用） |
| com.chua.common.support.concurrent.collapse.CollapseExecutorFactory | - | -（消费） | utils-support-spring-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-spring-starter/src/main/java/com/chua/spring/support/proxy/intercept/CollapsibleIntercept.java |

## 4. 任务：已完成

- ~~按 2026-12-24 JUnit 功能结论红线清理弱用例~~（2026-12-24，证据：`ConfigSourceProviderTest` 删除仅断言 SPI 注册名与实现类型的 `springProviderIsRegistered`；`emptyWhenNoContextIsWired` 改为先经公开入口 `SpringBeanUtils.setApplicationContext(null)` 清空接线，再断言 `getPropertySources()` 返回空列表（真实降级输出）；`bridgesRealSpringPropertySources` 保留真实 Spring 环境桥接读取断言；`mvn -o -f utils-support-parent-starter/pom.xml -pl utils-support-core-parent/utils-support-spring-starter test -Dtest=ConfigSourceProviderTest -Dmaven.test.skip=false -DskipTests=false`：Tests run: 2, Failures: 0, Errors: 0, Skipped: 0，与 `@Test` 2 一致）
- ~~Environment 占位符统一门户的 SpEL 落点（SpelPlaceholderResolver 收敛为委托 ExpressionResolvers 链，登记 PlaceholderResolver 索引 spel=com.chua.spring.support.lang.placeholder.SpelPlaceholderResolver）~~（2026-12-14，证据：spring-starter mvn -o compile BUILD SUCCESS；common EnvironmentPlaceholderPortalTest 7/7（独立无 Spring 路径）；真实 SpEL 实测见下一条）
- ~~真实 SpEL 求值实测（SpelExpressionPortalTest：真 AnnotationConfigApplicationContext + @beanName 引用 + ExpressionResolvers 聚合链 + SpelPlaceholderResolver 委托 + EnvironmentPlaceholderResolver 在 Spring 类路径下求值；实测修退化表达式 #{} 在 SpEL 与默认实现里 substring 越界抛 StringIndexOutOfBoundsException，现两处 resolve 先经 isSupport 守卫再剥包裹）~~（2026-12-14，证据：SpelExpressionPortalTest 5/5；common ExpressionResolverTest+EnvironmentPlaceholderPortalTest 11/11；三文件 BOM=0/NOT_UTF8=0/U+FFFD=0）
- ~~Environment 占位符门户生产级验收（SpEL 真链路复跑 + manual 属性递归展开回归）~~（2026-12-14，证据：SpelExpressionPortalTest+ConfigSourceProviderTest 8/8；common 回归 18/18；门户 19/19；@Test 5 与 surefire 一致）
- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：SpelExpressionResolver、SpringBeanDefinitionConfigInjector、SpringBeanDefinitionMethodInjector、SpringBeanDefinitionServiceInjector、SpringConfigSourceProvider、SpringServerHandlerAnnotationParser
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 2 个内部模块。占位符：`SpelPlaceholderResolver` 不持引擎，委托 common `ExpressionResolvers` 链（`spel` = `SpelExpressionResolver`）；`PlaceholderResolver` 索引已登记 `spel` 一行
- 易踩坑：`SpelExpressionResolver`/`DefaultExpressionResolver` 的 `resolve` 必须先经 `isSupport` 守卫再 `substring` 剥包裹——退化输入 `#{}`（长度 2）会越界抛 `StringIndexOutOfBoundsException`（2026-12-14 实测修）；SpEL 上下文变量语法为 `#name`，裸 `name` 无根对象时回 null；`getOrder()` 走接口默认 0，`@Spi(order=100)` 仅注解排序口径；其余为 2026-12-14 自动源码扫描填充，边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
