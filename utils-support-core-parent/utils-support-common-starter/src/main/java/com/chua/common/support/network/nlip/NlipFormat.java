package com.chua.common.support.network.nlip;

/**
 * NLIP（ECMA-430）报文 {@code format} 字段的取值。
 *
 * <p>规范 schema 定义六个取值：{@code text}、{@code token}、{@code structured}、
 * {@code binary}、{@code location}、{@code generic}；参考实现额外允许 {@code error}
 * （用于 {@code add_error_code} 系列）。本枚举一并收录七个值，解析容忍两套口径，
 * 输出一律使用小写字面量。</p>
 *
 * <p>报文类中的 {@code format} / {@code subformat} 仍以字符串承载，以便原样往返
 * 对端给出的非标准取值；本枚举用于构造时的取值集中与校验。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public enum NlipFormat {

    /**
     * 纯文本，{@code subformat} 通常是语言名（如 {@code english}）。
     */
    TEXT("text"),

    /**
     * 令牌，{@code subformat} 区分 {@code conversation} / {@code authentication} 等用途。
     */
    TOKEN("token"),

    /**
     * 结构化内容，{@code subformat} 声明内容类型（如 {@code JSON}）。
     */
    STRUCTURED("structured"),

    /**
     * 二进制内容，{@code subformat} 形如 {@code image/png}。
     */
    BINARY("binary"),

    /**
     * 位置，{@code subformat} 为 {@code text} 或 {@code gps}。
     */
    LOCATION("location"),

    /**
     * 错误，{@code subformat} 为 {@code code} 或 {@code text}。
     * <p>schema 未收录该值，仅参考实现使用，解析时容忍。</p>
     */
    ERROR("error"),

    /**
     * 泛化内容，{@code subformat} 由使用方自定义。
     */
    GENERIC("generic");

    /**
     * 报文中使用的字面量。
     */
    private final String value;

    NlipFormat(String value) {
        this.value = value;
    }

    /**
     * 返回报文中使用的字面量。
     *
     * @return 小写字面量
     */
    public String value() {
        return value;
    }

    /**
     * 按字面量解析，大小写无关、忽略首尾空白。
     *
     * @param format 报文字面量，可为 null
     * @return 匹配的枚举；null 或未知取值返回 null
     */
    public static NlipFormat from(String format) {
        if (null == format) {
            return null;
        }
        String expected = format.trim();
        for (NlipFormat item : values()) {
            if (item.value.equalsIgnoreCase(expected)) {
                return item;
            }
        }
        return null;
    }

    /**
     * 规范化字面量：命中枚举时返回小写字面量，否则原样返回。
     *
     * @param format 报文字面量，可为 null
     * @return 规范化后的字面量
     */
    public static String normalize(String format) {
        NlipFormat item = from(format);
        return null == item ? format : item.value;
    }

    /**
     * 判断取值是否属于已知格式。
     *
     * @param format 报文字面量
     * @return true 表示已知
     */
    public static boolean supports(String format) {
        return null != from(format);
    }
}
