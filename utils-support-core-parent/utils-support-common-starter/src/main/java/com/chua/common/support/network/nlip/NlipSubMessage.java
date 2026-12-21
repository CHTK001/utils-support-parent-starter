package com.chua.common.support.network.nlip;

import com.chua.common.support.lang.json.annotation.JsonName;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Objects;

/**
 * NLIP（ECMA-430）子报文：附在 {@link NlipMessage#getSubmessages()} 里的附加内容片段。
 *
 * <p>一个子报文由 {@code format} + {@code subformat} + {@code content} 三元组定位，
 * 可选 {@code label} 用于在同一报文中区分同类片段。字段名按规范为小写
 * （{@code format} / {@code subformat} / {@code content} / {@code label}），
 * 解析时大小写无关、输出固定小写且省略空字段。</p>
 *
 * <pre>{@code
 * NlipSubMessage msg = NlipSubMessage.of(NlipFormat.TOKEN, NlipReserved.CONVERSATION, "cid-1");
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public class NlipSubMessage {

    /**
     * 内容格式，见 {@link NlipFormat}。以字符串承载以便原样往返对端取值。
     */
    @JsonName("format")
    private String format;

    /**
     * 内容子格式，如 {@code english}、{@code JSON}、{@code code}、{@code image/png}。
     */
    @JsonName("subformat")
    private String subformat;

    /**
     * 内容本体，可为字符串、数字、布尔、对象或数组。
     */
    @JsonName("content")
    private Object content;

    /**
     * 片段标签，用于在同一报文的多段同类内容中区分。
     */
    @JsonName("label")
    private String label;

    /**
     * Jackson 反序列化所需的无参构造器。
     */
    public NlipSubMessage() {
    }

    /**
     * 构造子报文。
     *
     * @param format    内容格式
     * @param subformat 内容子格式
     * @param content   内容本体
     * @param label     片段标签，可为 null
     */
    public NlipSubMessage(String format, String subformat, Object content, String label) {
        this.format = format;
        this.subformat = subformat;
        this.content = content;
        this.label = label;
    }

    /**
     * 创建子报文（无标签）。
     *
     * @param format    内容格式，见 {@link NlipFormat}
     * @param subformat 内容子格式
     * @param content   内容本体
     * @return 子报文
     */
    public static NlipSubMessage of(NlipFormat format, String subformat, Object content) {
        return of(format, subformat, content, null);
    }

    /**
     * 创建子报文。
     *
     * @param format    内容格式，见 {@link NlipFormat}
     * @param subformat 内容子格式
     * @param content   内容本体
     * @param label     片段标签，可为 null
     * @return 子报文
     */
    public static NlipSubMessage of(NlipFormat format, String subformat, Object content, String label) {
        Objects.requireNonNull(format, "format 不能为空");
        return new NlipSubMessage(format.value(), subformat, content, label);
    }

    /**
     * 就地替换内容本体。
     *
     * @param content 新内容
     * @return 当前实例，支持链式调用
     */
    public NlipSubMessage updateContent(Object content) {
        this.content = content;
        return this;
    }

    /**
     * 按格式/子格式/标签提取内容，语义对齐参考实现 {@code extract_field}：
     * <ul>
     *   <li>{@code format} 必须相等（大小写无关），不存在「通配」；</li>
     *   <li>{@code subformat}、{@code label} 传 null 表示不比较，传值则大小写无关比较。</li>
     * </ul>
     *
     * @param format    期望格式
     * @param subformat 期望子格式，null 表示任意
     * @param label     期望标签，null 表示任意
     * @return 命中的内容；格式不匹配返回 null
     */
    public Object extractField(String format, String subformat, String label) {
        if (!NlipMessage.compare(format, this.format, false)) {
            return null;
        }
        if (!NlipMessage.compare(subformat, this.subformat, true)) {
            return null;
        }
        if (!NlipMessage.compare(label, this.label, true)) {
            return null;
        }
        return content;
    }

    /**
     * 按格式/子格式提取内容（标签不限）。
     *
     * @param format    期望格式
     * @param subformat 期望子格式，null 表示任意
     * @return 命中的内容；不匹配返回 null
     */
    public Object extractField(String format, String subformat) {
        return extractField(format, subformat, null);
    }

    /**
     * 内容格式。
     *
     * @return 格式字面量
     */
    public String getFormat() {
        return format;
    }

    /**
     * 设置内容格式。
     *
     * @param format 格式字面量
     */
    public void setFormat(String format) {
        this.format = format;
    }

    /**
     * 内容子格式。
     *
     * @return 子格式字面量
     */
    public String getSubformat() {
        return subformat;
    }

    /**
     * 设置内容子格式。
     *
     * @param subformat 子格式字面量
     */
    public void setSubformat(String subformat) {
        this.subformat = subformat;
    }

    /**
     * 内容本体。
     *
     * @return 内容
     */
    public Object getContent() {
        return content;
    }

    /**
     * 设置内容本体。
     *
     * @param content 内容
     */
    public void setContent(Object content) {
        this.content = content;
    }

    /**
     * 片段标签。
     *
     * @return 标签，可能为 null
     */
    public String getLabel() {
        return label;
    }

    /**
     * 设置片段标签。
     *
     * @param label 标签
     */
    public void setLabel(String label) {
        this.label = label;
    }

    /**
     * 判断该子报文是否为会话令牌。
     *
     * @return true 表示 format=token 且 subformat 以 conversation 开头
     */
    public boolean isConversationToken() {
        return NlipReserved.isToken(this.format) && NlipReserved.isConversation(this.subformat);
    }

    /**
     * 判断该子报文是否为鉴权令牌。
     *
     * @return true 表示 format=token 且 subformat 以 authentication 开头
     */
    public boolean isAuthenticationToken() {
        return NlipReserved.isToken(this.format) && NlipReserved.isAuthentication(this.subformat);
    }

    @Override
    public String toString() {
        return "NlipSubMessage{format=" + format + ", subformat=" + subformat
                + ", content=" + content + ", label=" + label + '}';
    }
}
