package com.chua.asynctask.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 声明一个 Spring Bean 是任务处理器。
 *
 * <p>被标注的类型必须是 {@link com.chua.asynctask.spi.TaskHandler} 的实现，且是 Spring Bean；
 * 装配层启动时收集并注册。名称全局唯一，重复即启动失败。</p>
 *
 * @since 4.0.0.51
 * @author CH
 */
@Documented
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface AsyncTaskHandler {

    /**
     * 处理器名称；留空取 Bean 名称。
     *
     * @return 名称
     */
    String value() default "";
}
