package com.chua.spring.support.lang.placeholder;

import com.chua.common.support.expression.ExpressionResolvers;
import com.chua.common.support.lang.placeholder.PlaceholderResolver;
import com.chua.common.support.spi.annotations.ConditionalOnClass;
import com.chua.common.support.spi.annotations.Spi;

import java.util.Map;

/**
 * Spring spel 占位符解析器：{@code #{...}} 表达式的 Spring 落点。
 *
 * <p>本身不持引擎：求值统一委托 common 的 {@link ExpressionResolvers} 链
 * （{@code spel} 实现即 {@code SpelExpressionResolver}，支持 {@code @beanName}
 * 引用 Spring 容器 Bean，如 {@code #{@config.getTimeout()}}）。
 * 本类只负责把 {@code #{...}} 文本转交该链，让
 * {@code PlaceholderResolver} SPI 链中出现 Spring 能力。</p>
 *
 * <p>非 {@code #{...}} 文本返回 null，交链中其它解析器（如 common 的
 * {@code environment} 门户）处理；不独立实现第二套 SpEL 求值（R4）。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Spi("spel")
@ConditionalOnClass("org.springframework.expression.spel.standard.SpelExpressionParser")
public class SpelPlaceholderResolver implements PlaceholderResolver {

    /**
     * 解析 {@code #{...}} 表达式：委托 Spring SpEL 链求值。
     *
     * @param placeholderName 占位符名，如 {@code #{1+1}} 或 {@code #{@bean.method()}}
     * @return 求值结果字符串；非 {@code #{...}} 或求值失败返回 null
     */
    @Override
    public String resolvePlaceholder(String placeholderName) {
        if (placeholderName == null) {
            return null;
        }
        String expression = placeholderName.trim();
        if (!expression.startsWith("#{") || !expression.endsWith("}")) {
            return null;
        }
        return ExpressionResolvers.resolve(expression, null, Map.of());
    }

    /**
     * 占位符解析器不直接查属性键（属性查询走 Environment 门户）。
     *
     * @param key 配置键
     * @return 恒为 null
     */
    @Override
    public String getProperty(String key) {
        return null;
    }
}
