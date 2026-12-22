package com.chua.common.support.matcher;

import java.util.List;

/**
 * 正则门户：跨实现的正则编译与匹配。
 *
 * <p>SPI 索引文件：{@code META-INF/extensions/com.chua.common.support.matcher.RegexProvider}</p>
 *
 * <p>默认实现 {@code JdkRegexProvider}（{@code @Spi("jdk")} + {@code @SpiDefault}）
 * 基于 JDK {@code java.util.regex.Pattern}，保证任何宿主零依赖即可用。</p>
 *
 * <p>高级实现（如 Hyperscan / PCRE2）作为可选模块通过 SPI 注册同名或新名，
 * 业务方通过 {@link RegexFactories#get(String)} 按名取用，避免直接绑定实现。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface RegexProvider {

    /**
     * 编译正则
     *
     * @param pattern 正则源
     * @return 已编译的正则句柄
     */
    CompiledRegex compile(String pattern);

    /**
     * 编译正则（指定标志）
     *
     * @param pattern 正则源
     * @param flags   标志位（见 {@link RegexFlags}）
     * @return 已编译的正则句柄
     */
    default CompiledRegex compile(String pattern, int flags) {
        return compile(pattern);
    }

    /**
     * 一次匹配（便捷入口）
     *
     * @param pattern 正则源
     * @param input   待匹配文本
     * @return 是否匹配
     */
    default boolean matches(String pattern, String input) {
        return compile(pattern).matches(input);
    }

    /**
     * 一次性查找全部匹配
     *
     * @param pattern 正则源
     * @param input   待匹配文本
     * @return 所有匹配项
     */
    default List<String> findAll(String pattern, String input) {
        return compile(pattern).findAll(input);
    }

    /**
     * 实现名
     *
     * @return 实现名
     */
    String name();
}
