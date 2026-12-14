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
 * <p>命中值若自身含 {@code ${...}}（如手动属性 {@code greeting=hello-${app.name}}）：
 * {@link DefaultEnvironment} 只展开配置源值、不展开手动属性，因此门户对命中字符串值
 * 再走一轮 {@code ${}} 展开（深度上限防环，环引用时响亮抛异常而非静默留残片）。</p>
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
     * 命中值递归展开的最大深度，防止循环引用无限递归。
     */
    private static final int MAX_VALUE_EXPANSION_DEPTH = 100;

    /**
     * 当前线程的展开深度：跨门户/svpr 边界的环引用靠它兜底
     * （每层 {@link StringValuePropertyResolver} 各自持 visited 集，跨层检测不到）。
     */
    private static final ThreadLocal<Integer> EXPANSION_DEPTH = ThreadLocal.withInitial(() -> 0);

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
     * 裸键直查。整段文本（含多个占位符）请用 {@link #resolveText(String)}，
     * 其单占位同样回本方法，保证文本与单表达式同口径。</p>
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
        // 2) 去掉包裹后交 PlaceholderSupport：函数/三元/数组与普通键
        //    前后缀取 support 配置（自定义前缀场景与 resolveText 同口径，不再硬编码 ${ }）；
        //    空前缀守卫：前缀为空串时 startsWith("") 恒真会把整串当 inner，
        //    故空前缀回落默认 ${ } 剥包裹（长度守卫同时防空包裹越界）。
        String prefix = support.getPlaceholderPrefix();
        String suffix = support.getPlaceholderSuffix();
        if (prefix == null || prefix.isEmpty()) {
            prefix = PlaceholderSupport.DEFAULT_PLACEHOLDER_PREFIX;
        }
        if (suffix == null || suffix.isEmpty()) {
            suffix = PlaceholderSupport.DEFAULT_PLACEHOLDER_SUFFIX;
        }
        String inner = expression;
        if (expression.startsWith(prefix) && expression.endsWith(suffix)
                && expression.length() >= prefix.length() + suffix.length()) {
            inner = expression.substring(prefix.length(), expression.length() - suffix.length());
        }
        String bySupport = support.resolvePlaceholder(inner);
        if (bySupport != null) {
            return expandValue(bySupport);
        }
        // 3) key:default 结构：按 support 分隔符拆 inner（自定义前缀时默认正则 ${...} 拆不到，
        //    故先走配置分隔符，未命中再回落默认结构原语）
        String separator = support.getValueSeparator();
        String keyPart = inner;
        String defaultPart = null;
        if (separator != null && !separator.isEmpty()) {
            int idx = inner.indexOf(separator);
            if (idx > 0) {
                keyPart = inner.substring(0, idx);
                defaultPart = inner.substring(idx + separator.length());
            }
        }
        if (defaultPart == null) {
            PlaceholderSupport.ParsedExpression parsed = PlaceholderSupport.parseExpression(expression);
            if (parsed.defaultValue() != null) {
                keyPart = parsed.key();
                defaultPart = parsed.defaultValue();
            }
        }
        String value = environment.getProperty(keyPart);
        if (value != null) {
            return expandValue(value);
        }
        if (defaultPart != null) {
            return expandValue(defaultPart);
        }
        // 4) 裸键直查
        return expandValue(environment.getProperty(inner));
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
     * 对命中字符串值做递归占位符展开（前缀取 support 配置，默认 {@code ${}}）。
     *
     * <p>手动属性值（如 {@code hello-${app.name}}）在 {@link DefaultEnvironment}
     * 里不展开（只展开配置源值），裸键查到的是含占位符的原文。此处逐轮展开：
     * 每轮把值当文本交 {@link #resolveText(String)}（函数/嵌套/循环检测齐全）；
     * 环引用时 {@code StringValuePropertyResolver} 抛
     * {@code IllegalArgumentException} 并向外冒泡——响亮失败优于静默残留。
     * 自定义前后缀（如 {@code [[ ]]}) 时同样按配置前缀判定，不得硬编码 {@code ${}}。</p>
     *
     * @param value 环境命中值，可为 null
     * @return 展开后的值；无占位符原样返回
     */
    private String expandValue(String value) {
        // 前缀空值回落默认 ${（与步2 剥包裹守卫同口径）：空串 contains 恒真不可作门槛，
        // 且手动值中的默认占位符须仍展开，不得因配置清空而静默留残片。
        String prefix = support.getPlaceholderPrefix();
        if (prefix == null || prefix.isEmpty()) {
            prefix = PlaceholderSupport.DEFAULT_PLACEHOLDER_PREFIX;
        }
        if (value == null || !value.contains(prefix)) {
            return value;
        }
        int depth = EXPANSION_DEPTH.get();
        if (depth > MAX_VALUE_EXPANSION_DEPTH) {
            throw new IllegalArgumentException("Circular placeholder reference in value: " + value);
        }
        EXPANSION_DEPTH.set(depth + 1);
        try {
            String current = value;
            for (int round = 0; round < MAX_VALUE_EXPANSION_DEPTH; round++) {
                String next = resolveText(current);
                if (next == null || next.equals(current) || !next.contains(prefix)) {
                    return next;
                }
                current = next;
            }
            throw new IllegalArgumentException("Circular placeholder reference in value: " + value);
        } finally {
            EXPANSION_DEPTH.set(depth);
        }
    }

    /**
     * 无展开直查：只按键取环境值，不再递归展开（供文本解析的单占位叶子使用）。
     *
     * @param key 配置键
     * @return 环境原值；不存在返回 null
     */
    String directProperty(String key) {
        return key == null ? null : environment.getProperty(key);
    }

    /**
     * 文本路径的单占位分发（不带 {@code ${}} 包裹）：与单表达式同构，但命中值不经
     * {@link #expandValue(String)}——值中的占位符由 {@code StringValuePropertyResolver}
     * 对替换值递归解析（parseStringValue），双重展开会绕过其循环检测。
     *
     * <p>顺序：函数/三元/数组（support，其底层 resolver 直连环境）→
     * {@code key:default}（环境取值，缺失回落默认原文）→ 普通键直查环境。</p>
     *
     * @param inner 单占位内容（不含前缀后缀）
     * @return 解析结果；无法解析返回 null（交 SVPR 按忽略/抛异常口径处理）
     */
    String resolveSingleInText(String inner) {
        if (inner == null) {
            return null;
        }
        String bySupport = support.resolvePlaceholder(inner);
        if (bySupport != null) {
            return bySupport;
        }
        String value = environment.getProperty(inner);
        if (value != null) {
            return value;
        }
        // key:default 结构（inner 已剥包裹）：用 parseExpression 的键优先口径
        PlaceholderSupport.ParsedExpression parsed = PlaceholderSupport.parseExpression("${" + inner + "}");
        if (parsed.defaultValue() != null) {
            String keyValue = environment.getProperty(parsed.key());
            return keyValue != null ? keyValue : parsed.defaultValue();
        }
        return null;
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
     * 其单占位经 {@link #resolveSingleInText(String)} 回本门户统一逻辑
     * （函数/三元/数组/默认值与单表达式同口径，命中值再由 SVPR 对值递归展开）。
     * {@code #{...}} 只在整串表达式入口（{@link #resolvePlaceholder(String)}）求值，
     * 文本中不展开。前缀/后缀/分隔符/忽略未解析等扫描配置取自本门户
     * {@link #getSupport()}。</p>
     *
     * @param text 原始文本
     * @return 解析后的文本；text 为 null 返回 null
     */
    public String resolveText(String text) {
        if (text == null) {
            return null;
        }
        // carrier 只作 StringValuePropertyResolver 的扫描配置载体（前缀/后缀/分隔符/开关透传）；
        // 单占位经下方匿名 resolver 回 resolveSingleInText —— 该方法内部的 support 求值
        // 走 support 自身的直连环境 resolver，不回本门户 resolvePlaceholder，故不递归。
        // 禁止把 support 自身 resolver 临时改指本门户（step2 互调无限递归，前轮已证伪）。
        PlaceholderSupport carrier = new PlaceholderSupport();
        carrier.setResolver(new PlaceholderResolver() {
            @Override
            public String resolvePlaceholder(String placeholderName) {
                return resolveSingleInText(placeholderName);
            }

            @Override
            public String getProperty(String key) {
                return directProperty(key);
            }
        });
        // 前后缀空值回落默认（与单表达式步2/expandValue 同口径）：
        // 空前缀透传给 SVPR 会 indexOf("") 恒 0 误判占位符起点，必须归一。
        String carrierPrefix = support.getPlaceholderPrefix();
        if (carrierPrefix == null || carrierPrefix.isEmpty()) {
            carrierPrefix = PlaceholderSupport.DEFAULT_PLACEHOLDER_PREFIX;
        }
        String carrierSuffix = support.getPlaceholderSuffix();
        if (carrierSuffix == null || carrierSuffix.isEmpty()) {
            carrierSuffix = PlaceholderSupport.DEFAULT_PLACEHOLDER_SUFFIX;
        }
        carrier.setPlaceholderPrefix(carrierPrefix);
        carrier.setPlaceholderSuffix(carrierSuffix);
        carrier.setValueSeparator(support.getValueSeparator());
        carrier.setIgnoreUnresolvablePlaceholders(support.isIgnoreUnresolvablePlaceholders());
        carrier.setFunctionEnabled(support.isFunctionEnabled());
        carrier.setTernaryEnabled(support.isTernaryEnabled());
        carrier.setArrayAccessEnabled(support.isArrayAccessEnabled());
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
