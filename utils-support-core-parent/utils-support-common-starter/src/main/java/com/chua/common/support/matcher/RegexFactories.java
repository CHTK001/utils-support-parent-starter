package com.chua.common.support.matcher;

import com.chua.common.support.spi.ServiceProvider;

import java.util.List;

/**
 * 正则门户门面：按 SPI 选实现，统一暴露常用入口。
 *
 * <p>SPI 索引文件：{@code META-INF/extensions/com.chua.common.support.matcher.RegexProvider}</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class RegexFactories {

    private RegexFactories() {
    }

    /**
     * 默认实现
     *
     * @return 默认实现
     * @throws IllegalStateException 没有任何实现时抛出
     */
    public static RegexProvider provider() {
        RegexProvider impl = ServiceProvider.of(RegexProvider.class).getExtension("");
        if (impl == null) {
            throw new IllegalStateException("未找到 RegexProvider 实现；请确认已引入 utils-support-common-starter");
        }
        return impl;
    }

    /**
     * 按名字取实现
     *
     * @param name SPI 名
     * @return 实现
     * @throws IllegalStateException 未注册时抛出
     */
    public static RegexProvider provider(String name) {
        RegexProvider impl = ServiceProvider.of(RegexProvider.class).getExtension(name);
        if (impl == null) {
            throw new IllegalStateException("RegexProvider 未注册实现: " + name);
        }
        return impl;
    }

    /**
     * 编译正则
     *
     * @param pattern 正则源
     * @return 已编译句柄
     */
    public static CompiledRegex compile(String pattern) {
        return provider().compile(pattern);
    }

    /**
     * 编译正则（指定标志）
     *
     * @param pattern 正则源
     * @param flags   标志位
     * @return 已编译句柄
     */
    public static CompiledRegex compile(String pattern, int flags) {
        return provider().compile(pattern, flags);
    }

    /**
     * 一次性匹配
     *
     * @param pattern 正则源
     * @param input   待匹配文本
     * @return 是否匹配
     */
    public static boolean matches(String pattern, String input) {
        return provider().matches(pattern, input);
    }

    /**
     * 一次性查找全部
     *
     * @param pattern 正则源
     * @param input   待匹配文本
     * @return 所有匹配项
     */
    public static List<String> findAll(String pattern, String input) {
        return provider().findAll(pattern, input);
    }
}
