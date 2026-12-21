package com.chua.common.support.network.nlip;

/**
 * NLIP（ECMA-430）保留取值判定。
 *
 * <p>规范为几个字段保留固定取值，本类集中这些判定，避免各处重复写字符串比较：</p>
 * <ul>
 *   <li>{@code format=token} 时，{@code subformat} 以 {@code authentication} 开头表示鉴权令牌、
 *       以 {@code conversation} 开头表示会话令牌；判定为「前缀」而非等值，允许
 *       {@code conversation-1} 这类带后缀的形式。</li>
 *   <li>{@code messagetype} 等于 {@code control} 表示控制报文，判定为等值。</li>
 * </ul>
 *
 * <p>所有比较均大小写无关，与参考实现一致。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class NlipReserved {

    /**
     * 鉴权令牌的保留子格式前缀。
     */
    public static final String AUTHENTICATION = "authentication";

    /**
     * 会话令牌的保留子格式前缀。
     */
    public static final String CONVERSATION = "conversation";

    /**
     * 控制报文的保留消息类型。
     */
    public static final String CONTROL = "control";

    /**
     * 令牌格式字面量。
     */
    public static final String TOKEN = "token";

    private NlipReserved() {
    }

    /**
     * 判断是否为令牌格式。
     *
     * @param format 报文格式
     * @return true 表示 format=token
     */
    public static boolean isToken(String format) {
        return null != format && TOKEN.equalsIgnoreCase(format.trim());
    }

    /**
     * 判断子格式是否表示鉴权令牌。
     *
     * @param subformat 子格式
     * @return true 表示以 authentication 开头
     */
    public static boolean isAuthentication(String subformat) {
        return startsWith(subformat, AUTHENTICATION);
    }

    /**
     * 判断子格式是否表示会话令牌。
     *
     * @param subformat 子格式
     * @return true 表示以 conversation 开头
     */
    public static boolean isConversation(String subformat) {
        return startsWith(subformat, CONVERSATION);
    }

    /**
     * 判断子格式是否属于保留取值（鉴权令牌或会话令牌）。
     *
     * @param subformat 子格式
     * @return true 表示属于保留取值
     */
    public static boolean isReserved(String subformat) {
        return isAuthentication(subformat) || isConversation(subformat);
    }

    /**
     * 判断消息类型是否为控制报文。
     *
     * <p>与保留子格式不同，控制报文按等值判定（{@code control}），
     * 因此 {@code controller} 不会被误判。</p>
     *
     * @param messageType 消息类型
     * @return true 表示控制报文
     */
    public static boolean isControl(String messageType) {
        return null != messageType && CONTROL.equalsIgnoreCase(messageType.trim());
    }

    /**
     * 取出保留前缀之后的后缀部分，并去除首尾空白。
     *
     * <p>语义对齐参考实现 {@code get_suffix}：命中鉴权前缀时按鉴权前缀截取，
     * 否则命中会话前缀时按会话前缀截取，都不命中则原样返回。</p>
     *
     * @param field     子格式字段，可为 null
     * @param separator 前缀与后缀之间的分隔符，可为空字符串
     * @return 后缀；入参为 null 时返回 null
     */
    public static String suffixOf(String field, String separator) {
        if (null == field) {
            return null;
        }
        String sep = null == separator ? "" : separator;
        if (isAuthentication(field)) {
            return cut(field, AUTHENTICATION, sep);
        }
        if (isConversation(field)) {
            return cut(field, CONVERSATION, sep);
        }
        return field;
    }

    /**
     * 取出保留前缀之后的后缀（无分隔符）。
     *
     * @param field 子格式字段
     * @return 后缀；入参为 null 时返回 null
     */
    public static String suffixOf(String field) {
        return suffixOf(field, "");
    }

    /**
     * 截取前缀之后的文本并去空白。
     *
     * @param field     原始文本
     * @param prefix    前缀
     * @param separator 分隔符
     * @return 后缀文本
     */
    private static String cut(String field, String prefix, String separator) {
        int from = prefix.length() + separator.length();
        if (field.length() <= from) {
            return "";
        }
        return field.substring(from).trim();
    }

    /**
     * 前缀判断，大小写无关。
     *
     * @param value  待判断文本
     * @param prefix 前缀
     * @return true 表示以前缀开头
     */
    private static boolean startsWith(String value, String prefix) {
        if (null == value) {
            return false;
        }
        String text = value.trim();
        return text.length() >= prefix.length() && text.regionMatches(true, 0, prefix, 0, prefix.length());
    }
}
