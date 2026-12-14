package com.chua.common.support.lang.placeholder;

import com.chua.common.support.converter.Converter;
import com.chua.common.support.expression.ExpressionResolvers;
import com.chua.common.support.objects.environment.DefaultEnvironment;
import com.chua.common.support.objects.environment.Environment;
import com.chua.common.support.spi.annotations.Spi;

import java.util.Map;

/**
 * 统一占位符门户 SPI：把 {@link Environment}（含 Spring Environment 适配）、
 * {@link PlaceholderSupport} 函数能力与 {@code #{...}} 表达式链收敛为一处。
 *
 * <p>无 Spring 依赖：独立使用只靠 common 本身即可解析
 * {@code ${key}} / {@code ${key:default}}、函数 {@code ${now(...)}}、
 * 三元表达式与数组下标；Spring 在场时 SpEL 由 utils-spring-starter 的
 * {@code ExpressionResolver} 实现经链自动接入（本类不内嵌引擎）。</p>
 *
 * <p><b>解析顺序（命中即返回）：</b></p>
 * <ol>
 *   <li>{@code #{...}} — 交 {@code ExpressionResolver} 链；</li>
 *   <li>函数 / 三元 / 数组 — {@link PlaceholderSupport}（其底层变量查找
 *       直连 {@link Environment}，不会回到本门户，避免递归）；</li>
 *   <li>{@code ${key:default}} 结构 — {@link PlaceholderSupport#parseExpression}
 *       拆键与默认值后查环境，缺失回落默认值；</li>
 *   <li>裸键直查。</li>
 * </ol>
 *
 * <p><b>独立使用</b>（无容器）：</p>
 * <pre>{@code
 * EnvironmentPlaceholderResolver resolver = new EnvironmentPlaceholderResolver(env);
 * String value = resolver.resolve("${server.port:8080}");
 * }</pre>
 *
 * <p><b>容器内</b>：{@code ObjectContext#getEnvironment()} 返回的
 * {@link Environment} 亦可直接调用 {@link Environment#resolvePlaceholder(String)}
 * 等默认方法，走同一门户。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("environment")
public class EnvironmentPlaceholderResolver implements PlaceholderResolver {

    /**
     * 与门户绑定的环境（最高优先级的属性来源）。
     */
    private final Environment environment;

    /**
     * 函数/三元/数组能力委托；底层变量查找直连环境（不回指本门户）。
     */
    private final PlaceholderSupport support;

    /**
     * 构造指定环境门户。
     *
     * @param environment 环境配置，不可为 null
     */
    public EnvironmentPlaceholderResolver(Environment environment) {
        if (environment == null) {
            throw new IllegalArgumentException("Environment 不能为空");
        }
        this.environment = environment;
        this.support = new PlaceholderSupport();
        // 底层变量查找直连环境：三元条件、数组取值等内部求值只查环境本身，
        // 不回本门户，避免 support → portal → support 递归。
        this.support.setResolver(new PlaceholderResolver() {
            @Override
            public String resolvePlaceholder(String placeholderName) {
                return placeholderName == null ? null : environment.getProperty(placeholderName);
            }

            @Override
            public String getProperty(String key) {
                return key == null ? null : environment.getProperty(key);
            }
        });
    }

    /**
     * 构造默认环境门户（手动属性 + 配置源聚合，即 {@link DefaultEnvironment}）。
     *
     * <p>供 SPI 无参实例化；Spring 在场时配置源含 Spring Environment 适配。</p>
     */
    public EnvironmentPlaceholderResolver() {
        this(new DefaultEnvironment());
    }

    /**
     * 解析单个占位符表达式（可带 {@code ${}} 包裹，也可为裸键名）。
     *
     * <p>顺序：{@code #{...}} → 函数/三元/数组 → {@code ${key:default}} →
     * 裸键直查。整段文本（含多个占位符）请用 {@link #resolveText(String)}。</p>
     *
     * @param placeholderName 占位符表达式或键名
     * @return 解析结果；无法解析返回 null
     */
    @Override
    public String resolvePlaceholder(String placeholderName) {
        if (placeholderName == null) {
            return null;
        }
        String expression = placeholderName.trim();
        // 1) #{...} 表达式：转发到 ExpressionResolver 链（Spring 在场为 SpEL）
        if (expression.startsWith("#{") && expression.endsWith("}")) {
            return ExpressionResolvers.resolve(expression, null, Map.of());
        }
        // 2) 去掉 ${} 包裹后交 PlaceholderSupport：函数/三元/数组与普通键
        String inner = expression;
        if (expression.startsWith("${") && expression.endsWith("}")) {
            inner = expression.substring(2, expression.length() - 1);
        }
        String bySupport = support.resolvePlaceholder(inner);
        if (bySupport != null) {
            return bySupport;
        }
        // 3) ${key:default} 结构：环境取值，缺失回落默认值
        PlaceholderSupport.ParsedExpression parsed = PlaceholderSupport.parseExpression(expression);
        String value = environment.getProperty(parsed.key());
        if (value != null) {
            return value;
        }
        if (parsed.defaultValue() != null) {
            return parsed.defaultValue();
        }
        // 4) 裸键直查
        return environment.getProperty(inner);
    }

    /**
     * 直接按键取属性（不做表达式结构解析）。
     *
     * @param key 配置键
     * @return 属性值；不存在返回 null
     */
    @Override
    public String getProperty(String key) {
        if (key == null) {
            return null;
        }
        return environment.getProperty(key);
    }

    /**
     * 按目标类型解析完整表达式（占位或 {@code #{...}}）。
     *
     * @param expression 表达式，如 {@code ${server.port:8080}}
     * @param targetType 目标类型
     * @param <T>        泛型类型
     * @return 解析并转换后的值；无法解析返回 null
     */
    public <T> T resolve(String expression, Class<T> targetType) {
        if (expression == null || targetType == null) {
            return null;
        }
        // 先走字符串门户：函数/三元/#{...}/${key:default} 统一在这里收敛
        String resolved = resolvePlaceholder(expression);
        if (resolved == null) {
            // 整串本身就是键名时兜底直查（与 AbstractBeanDefinition 的回落口径一致）
            Object direct = environment.getProperty(expression, targetType);
            return direct != null ? targetType.cast(direct) : null;
        }
        if (targetType == String.class) {
            return targetType.cast(resolved);
        }
        return Converter.convertIfNecessary(resolved, targetType);
    }

    /**
     * 对整段文本做占位符解析（多占位、嵌套、默认值、函数）。
     *
     * <p>复用 {@link StringValuePropertyResolver} 的嵌套与循环引用检测；
     * 其单占位解析回指本门户，故函数/三元在文本中同样可用。
     * {@code #{...}} 只在整串表达式入口（{@link #resolvePlaceholder(String)}）求值，
     * 文本中不展开。</p>
     *
     * @param text 原始文本
     * @return 解析后的文本；text 为 null 返回 null
     */
    public String resolveText(String text) {
        if (text == null) {
            return null;
        }
        // StringValuePropertyResolver 在构造时取 support.getResolver()；
        // 以本门户为其单占位解析器，函数/三元/默认值统一走门户第 2~4 步。
        PlaceholderSupport carrier = new PlaceholderSupport();
        carrier.setResolver(this);
        return new StringValuePropertyResolver(carrier).resolvePlaceholders(text);
    }

    /**
     * 获取绑定的环境。
     *
     * @return 环境配置
     */
    public Environment getEnvironment() {
        return environment;
    }

    /**
     * 获取底层函数支持实例（需要注册自定义函数时经此扩展）。
     *
     * @return PlaceholderSupport 实例
     */
    public PlaceholderSupport getSupport() {
        return support;
    }
}
