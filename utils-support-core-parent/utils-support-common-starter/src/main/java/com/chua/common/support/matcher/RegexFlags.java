package com.chua.common.support.matcher;

/**
 * 正则编译标志位。
 *
 * <p>与 JDK {@code java.util.regex.Pattern} 的常用标志位对齐；不同后端可以按需实现
 * 子集，未实现的标志位必须被忽略而不是抛出异常，避免切换后端时业务代码被迫改。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class RegexFlags {

    /**
     * 不区分大小写
     */
    public static final int CASE_INSENSITIVE = 0x0002;

    /**
     * 多行模式
     */
    public static final int MULTILINE = 0x0008;

    /**
     * 点号匹配所有字符（含换行）
     */
    public static final int DOTALL = 0x0020;

    /**
     * Unicode 大小写折叠
     */
    public static final int UNICODE_CASE = 0x0040;

    /**
     * 字面量模式（禁止元字符）
     */
    public static final int LITERAL = 0x0010;

    /**
     * Unix 行模式
     */
    public static final int UNIX_LINES = 0x0001;

    /**
     * 注释模式（允许空白与 {@code #} 注释）
     */
    public static final int COMMENTS = 0x0004;

    /**
     * 组合便捷常量
     */
    public static final int CASE_INSENSITIVE_UNICODE = CASE_INSENSITIVE | UNICODE_CASE;

    private RegexFlags() {
    }
}
