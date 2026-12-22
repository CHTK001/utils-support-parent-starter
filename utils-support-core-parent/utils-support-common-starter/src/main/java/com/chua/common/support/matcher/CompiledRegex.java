package com.chua.common.support.matcher;

import java.util.List;

/**
 * 已编译正则句柄。
 *
 * <p>实现必须是线程安全的，可被多个线程并发调用。{@link #pattern()} 返回原始正则源，
 * 便于日志与调试。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface CompiledRegex {

    /**
     * 原始正则源
     *
     * @return 原始正则源
     */
    String pattern();

    /**
     * 整体匹配（等价于 {@code Matcher.matches()}）
     *
     * @param input 待匹配文本
     * @return 是否匹配
     */
    boolean matches(String input);

    /**
     * 任意位置匹配（等价于 {@code Matcher.find()}）
     *
     * @param input 待匹配文本
     * @return 是否匹配
     */
    boolean find(String input);

    /**
     * 查找全部匹配的完整子串
     *
     * @param input 待匹配文本
     * @return 所有匹配子串（按出现顺序）
     */
    List<String> findAll(String input);

    /**
     * 替换所有匹配
     *
     * @param input       待匹配文本
     * @param replacement 替换串（支持 {@code $1} 等反向引用）
     * @return 替换后文本
     */
    String replaceAll(String input, String replacement);

    /**
     * 切分
     *
     * @param input 待匹配文本
     * @return 切分结果
     */
    String[] split(String input);
}
