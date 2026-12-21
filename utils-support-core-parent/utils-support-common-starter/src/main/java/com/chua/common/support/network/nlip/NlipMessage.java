package com.chua.common.support.network.nlip;

import com.chua.common.support.lang.json.Json;
import com.chua.common.support.lang.json.annotation.JsonName;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * NLIP（ECMA-430）报文。
 *
 * <p>NLIP 是一次 HTTP 往返里承载的「消息信封」：顶层由 {@code format}/{@code subformat}/{@code content}
 * 三元组给出主内容，可选的 {@link #getSubmessages()} 承载附加片段（文本、令牌、结构化数据、
 * 二进制、位置、错误等）。字段名按规范为小写，序列化时省略空字段
 * （参考实现 {@code model_dump_json(exclude_none=True)}）。</p>
 *
 * <h2>用法</h2>
 * <pre>{@code
 * // 工厂方法构造
 * NlipMessage msg = NlipMessage.createText("你好");
 * msg.addText("第二段", "chinese");
 * msg.addJson(Map.of("k", "v"));
 * msg.addConversationToken("cid-1");
 *
 * try (NlipClient client = NlipClient.create("http://127.0.0.1:8000/nlip")) {
 *     NlipMessage reply = client.send(msg);
 *     System.out.println(reply.extractText(null));
 * }
 * }</pre>
 *
 * <p>与参考实现的差异（均为修正，不改变报文语义）：</p>
 * <ul>
 *   <li>错误片段拆成 {@link #addErrorCode}（{@code subformat=code}）与
 *       {@link #addErrorText}（{@code subformat=text}）——参考实现两个方法同名，
 *       后者覆盖前者，导致「错误码」实际写成了「错误描述」。</li>
 *   <li>{@link #findLabeledSubmessage} 在无子报文时返回 null 而不是抛空指针。</li>
 *   <li>{@link #extractConversationToken} 支持传入 label（参考实现丢参）。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.51
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public class NlipMessage {

    /**
     * 文本片段的默认语言子格式。
     */
    public static final String DEFAULT_LANGUAGE = "english";

    /**
     * 结构化 JSON 片段的子格式字面量（规范写作大写）。
     */
    public static final String JSON_SUBFORMAT = "JSON";

    /**
     * 消息类型，如 {@code control}；业务报文通常为 null。
     */
    @JsonName("messagetype")
    private String messageType;

    /**
     * 主内容格式，见 {@link NlipFormat}。
     */
    @JsonName("format")
    private String format;

    /**
     * 主内容子格式。
     */
    @JsonName("subformat")
    private String subformat;

    /**
     * 主内容本体。
     */
    @JsonName("content")
    private Object content;

    /**
     * 主内容标签。
     */
    @JsonName("label")
    private String label;

    /**
     * 附加片段列表，可为 null。
     */
    @JsonName("submessages")
    private List<NlipSubMessage> submessages;

    /**
     * Jackson 反序列化所需的无参构造器。
     */
    public NlipMessage() {
    }

    /**
     * 构造报文。
     *
     * @param format    主内容格式
     * @param subformat 主内容子格式
     * @param content   主内容本体
     * @param label     主内容标签，可为 null
     */
    public NlipMessage(String format, String subformat, Object content, String label) {
        this.format = format;
        this.subformat = subformat;
        this.content = content;
        this.label = label;
    }

    // ------------------------------------------------------------------
    // 工厂方法：对齐参考实现 NLIP_Factory
    // ------------------------------------------------------------------

    /**
     * 创建文本报文。
     *
     * @param content     文本内容
     * @param language    语言子格式，null 时用 {@code english}
     * @param messageType 消息类型，可为 null
     * @param label       标签，可为 null
     * @return 报文
     */
    public static NlipMessage createText(String content, String language, String messageType, String label) {
        NlipMessage message = new NlipMessage(NlipFormat.TEXT.value(),
                null == language ? DEFAULT_LANGUAGE : language, content, label);
        message.messageType = messageType;
        return message;
    }

    /**
     * 创建文本报文（英语、无消息类型、无标签）。
     *
     * @param content 文本内容
     * @return 报文
     */
    public static NlipMessage createText(String content) {
        return createText(content, null, null, null);
    }

    /**
     * 创建控制报文。
     *
     * <p>参考实现的假设是「控制报文总是文本」，故固定 {@code format=text}、
     * {@code messagetype=control}。</p>
     *
     * @param content  控制指令文本
     * @param language 语言子格式，null 时用 {@code english}
     * @param label    标签，可为 null
     * @return 报文
     */
    public static NlipMessage createControl(String content, String language, String label) {
        NlipMessage message = new NlipMessage(NlipFormat.TEXT.value(),
                null == language ? DEFAULT_LANGUAGE : language, content, label);
        message.messageType = NlipReserved.CONTROL;
        return message;
    }

    /**
     * 创建控制报文（英语、无标签）。
     *
     * @param content 控制指令文本
     * @return 报文
     */
    public static NlipMessage createControl(String content) {
        return createControl(content, null, null);
    }

    /**
     * 创建令牌报文。
     *
     * @param token       令牌内容
     * @param tokenType   令牌用途子格式（如 {@code conversation}）
     * @param messageType 消息类型，可为 null
     * @param label       标签，可为 null
     * @return 报文
     */
    public static NlipMessage createToken(String token, String tokenType, String messageType, String label) {
        NlipMessage message = new NlipMessage(NlipFormat.TOKEN.value(), tokenType, token, label);
        message.messageType = messageType;
        return message;
    }

    /**
     * 创建结构化 JSON 报文。
     *
     * @param json        结构化内容，通常是 Map 或 List
     * @param messageType 消息类型，可为 null
     * @param label       标签，可为 null
     * @return 报文
     */
    public static NlipMessage createJson(Object json, String messageType, String label) {
        NlipMessage message = new NlipMessage(NlipFormat.STRUCTURED.value(),
                JSON_SUBFORMAT, json, label);
        message.messageType = messageType;
        return message;
    }

    /**
     * 创建结构化内容报文（自定义内容类型）。
     *
     * @param content     结构化内容
     * @param contentType 内容类型子格式
     * @param messageType 消息类型，可为 null
     * @param label       标签，可为 null
     * @return 报文
     */
    public static NlipMessage createStructured(Object content, String contentType, String messageType, String label) {
        NlipMessage message = new NlipMessage(NlipFormat.STRUCTURED.value(),
                contentType, content, label);
        message.messageType = messageType;
        return message;
    }

    /**
     * 创建二进制报文。
     *
     * <p>子格式按参考实现拼成 {@code "<类型>/<编码>"}，如 {@code image/png}。</p>
     *
     * @param content     二进制内容
     * @param binaryType  类型，如 {@code image}
     * @param encoding    编码，如 {@code png}
     * @param messageType 消息类型，可为 null
     * @param label       标签，可为 null
     * @return 报文
     */
    public static NlipMessage createBinary(Object content, String binaryType, String encoding,
                                          String messageType, String label) {
        NlipMessage message = new NlipMessage(NlipFormat.BINARY.value(),
                binaryType + "/" + encoding, content, label);
        message.messageType = messageType;
        return message;
    }

    /**
     * 创建图片报文。
     *
     * @param content     图片内容
     * @param encoding    编码，如 {@code png}
     * @param messageType 消息类型，可为 null
     * @param label       标签，可为 null
     * @return 报文
     */
    public static NlipMessage createImage(Object content, String encoding, String messageType, String label) {
        return createBinary(content, "image", encoding, messageType, label);
    }

    /**
     * 创建音频报文。
     *
     * @param content     音频内容
     * @param encoding    编码，如 {@code wav}
     * @param messageType 消息类型，可为 null
     * @param label       标签，可为 null
     * @return 报文
     */
    public static NlipMessage createAudio(Object content, String encoding, String messageType, String label) {
        return createBinary(content, "audio", encoding, messageType, label);
    }

    /**
     * 创建视频报文。
     *
     * @param content     视频内容
     * @param encoding    编码，如 {@code mp4}
     * @param messageType 消息类型，可为 null
     * @param label       标签，可为 null
     * @return 报文
     */
    public static NlipMessage createVideo(Object content, String encoding, String messageType, String label) {
        return createBinary(content, "video", encoding, messageType, label);
    }

    /**
     * 创建文本位置报文。
     *
     * @param location    位置描述
     * @param messageType 消息类型，可为 null
     * @param label       标签，可为 null
     * @return 报文
     */
    public static NlipMessage createLocationText(String location, String messageType, String label) {
        NlipMessage message = new NlipMessage(NlipFormat.LOCATION.value(), "text", location, label);
        message.messageType = messageType;
        return message;
    }

    /**
     * 创建 GPS 位置报文。
     *
     * @param location    GPS 坐标描述
     * @param messageType 消息类型，可为 null
     * @param label       标签，可为 null
     * @return 报文
     */
    public static NlipMessage createLocationGps(String location, String messageType, String label) {
        NlipMessage message = new NlipMessage(NlipFormat.LOCATION.value(), "gps", location, label);
        message.messageType = messageType;
        return message;
    }

    /**
     * 创建错误码报文（{@code subformat=code}）。
     *
     * @param errorCode   错误码
     * @param messageType 消息类型，可为 null
     * @param label       标签，可为 null
     * @return 报文
     */
    public static NlipMessage createErrorCode(String errorCode, String messageType, String label) {
        NlipMessage message = new NlipMessage(NlipFormat.ERROR.value(), "code", errorCode, label);
        message.messageType = messageType;
        return message;
    }

    /**
     * 创建错误描述报文（{@code subformat=text}）。
     *
     * @param description 错误描述
     * @param messageType 消息类型，可为 null
     * @param label       标签，可为 null
     * @return 报文
     */
    public static NlipMessage createErrorText(String description, String messageType, String label) {
        NlipMessage message = new NlipMessage(NlipFormat.ERROR.value(), "text", description, label);
        message.messageType = messageType;
        return message;
    }

    /**
     * 创建泛化报文。
     *
     * @param content     内容
     * @param subformat   自定义子格式
     * @param messageType 消息类型，可为 null
     * @param label       标签，可为 null
     * @return 报文
     */
    public static NlipMessage createGeneric(Object content, String subformat, String messageType, String label) {
        NlipMessage message = new NlipMessage(NlipFormat.GENERIC.value(), subformat, content, label);
        message.messageType = messageType;
        return message;
    }

    // ------------------------------------------------------------------
    // 语义判定
    // ------------------------------------------------------------------

    /**
     * 是否为控制报文。
     *
     * @return true 表示 {@code messagetype=control}
     */
    public boolean isControlMessage() {
        return NlipReserved.isControl(messageType);
    }

    /**
     * 追加子报文。
     *
     * @param subMessage 子报文，null 时忽略
     * @return 当前实例，支持链式调用
     */
    public NlipMessage addSubmessage(NlipSubMessage subMessage) {
        if (null == subMessage) {
            return this;
        }
        if (null == submessages) {
            submessages = new ArrayList<>();
        }
        submessages.add(subMessage);
        return this;
    }

    /**
     * 追加会话令牌片段；已存在且未要求覆盖时保持原值。
     *
     * @param conversationToken 会话令牌
     * @param forceChange       true 表示覆盖已存在的令牌内容
     * @param label             标签，可为 null
     * @return 当前实例，支持链式调用
     */
    public NlipMessage addConversationToken(String conversationToken, boolean forceChange, String label) {
        Object existing = extractConversationToken(label);
        if (null == existing) {
            addSubmessage(NlipSubMessage.of(NlipFormat.TOKEN, NlipReserved.CONVERSATION, conversationToken, label));
            return this;
        }
        if (forceChange && null != submessages) {
            for (NlipSubMessage item : submessages) {
                if (NlipReserved.isConversation(item.getSubformat())
                        && compare(label, item.getLabel(), true)) {
                    item.updateContent(conversationToken);
                }
            }
        }
        return this;
    }

    /**
     * 追加会话令牌片段；已存在时不覆盖。
     *
     * @param conversationToken 会话令牌
     * @return 当前实例，支持链式调用
     */
    public NlipMessage addConversationToken(String conversationToken) {
        return addConversationToken(conversationToken, false, null);
    }

    /**
     * 追加鉴权令牌片段；已存在时不重复添加（与参考实现一致）。
     *
     * @param token 鉴权令牌
     * @param label 标签，可为 null
     * @return 当前实例，支持链式调用
     */
    public NlipMessage addAuthenticationToken(String token, String label) {
        Object existing = extractAuthenticationToken(label);
        if (null == existing) {
            addSubmessage(NlipSubMessage.of(NlipFormat.TOKEN, NlipReserved.AUTHENTICATION, token, label));
        }
        return this;
    }

    /**
     * 追加鉴权令牌片段（无标签）。
     *
     * @param token 鉴权令牌
     * @return 当前实例，支持链式调用
     */
    public NlipMessage addAuthenticationToken(String token) {
        return addAuthenticationToken(token, null);
    }

    // ------------------------------------------------------------------
    // 内容追加：对齐参考实现 add_*
    // ------------------------------------------------------------------

    /**
     * 追加文本片段。
     *
     * @param content  文本内容
     * @param language 语言子格式，null 时用 {@code english}
     * @param label    标签，可为 null
     * @return 当前实例，支持链式调用
     */
    public NlipMessage addText(String content, String language, String label) {
        return addSubmessage(NlipSubMessage.of(NlipFormat.TEXT,
                null == language ? DEFAULT_LANGUAGE : language, content, label));
    }

    /**
     * 追加文本片段（英语、无标签）。
     *
     * @param content 文本内容
     * @return 当前实例，支持链式调用
     */
    public NlipMessage addText(String content) {
        return addText(content, null, null);
    }

    /**
     * 追加令牌片段；{@code tokenType} 命中保留前缀时改走会话/鉴权令牌通道。
     *
     * @param token     令牌内容
     * @param tokenType 令牌用途子格式
     * @param label     标签，可为 null
     * @return 当前实例，支持链式调用
     */
    public NlipMessage addToken(String token, String tokenType, String label) {
        if (NlipReserved.isAuthentication(tokenType)) {
            return addAuthenticationToken(token, label);
        }
        if (NlipReserved.isConversation(tokenType)) {
            return addConversationToken(token, false, label);
        }
        return addSubmessage(NlipSubMessage.of(NlipFormat.TOKEN, tokenType, token, label));
    }

    /**
     * 追加结构化 JSON 片段（{@code subformat=JSON}）。
     *
     * @param json  结构化内容
     * @param label 标签，可为 null
     * @return 当前实例，支持链式调用
     */
    public NlipMessage addJson(Object json, String label) {
        return addSubmessage(NlipSubMessage.of(NlipFormat.STRUCTURED, JSON_SUBFORMAT, json, label));
    }

    /**
     * 追加结构化 JSON 片段（无标签）。
     *
     * @param json 结构化内容
     * @return 当前实例，支持链式调用
     */
    public NlipMessage addJson(Object json) {
        return addJson(json, null);
    }

    /**
     * 追加结构化文本片段。
     *
     * @param content     结构化文本
     * @param contentType 内容类型子格式
     * @param label       标签，可为 null
     * @return 当前实例，支持链式调用
     */
    public NlipMessage addStructuredText(String content, String contentType, String label) {
        return addSubmessage(NlipSubMessage.of(NlipFormat.STRUCTURED, contentType, content, label));
    }

    /**
     * 追加二进制片段，子格式拼成 {@code "<类型>/<编码>"}。
     *
     * @param content    二进制内容
     * @param binaryType 类型，如 {@code image}
     * @param encoding   编码，如 {@code png}
     * @param label      标签，可为 null
     * @return 当前实例，支持链式调用
     */
    public NlipMessage addBinary(Object content, String binaryType, String encoding, String label) {
        return addSubmessage(NlipSubMessage.of(NlipFormat.BINARY,
                binaryType + "/" + encoding, content, label));
    }

    /**
     * 追加图片片段。
     *
     * @param content  图片内容
     * @param encoding 编码，如 {@code png}
     * @param label    标签，可为 null
     * @return 当前实例，支持链式调用
     */
    public NlipMessage addImage(Object content, String encoding, String label) {
        return addBinary(content, "image", encoding, label);
    }

    /**
     * 追加音频片段。
     *
     * @param content  音频内容
     * @param encoding 编码，如 {@code wav}
     * @param label    标签，可为 null
     * @return 当前实例，支持链式调用
     */
    public NlipMessage addAudio(Object content, String encoding, String label) {
        return addBinary(content, "audio", encoding, label);
    }

    /**
     * 追加视频片段。
     *
     * @param content  视频内容
     * @param encoding 编码，如 {@code mp4}
     * @param label    标签，可为 null
     * @return 当前实例，支持链式调用
     */
    public NlipMessage addVideo(Object content, String encoding, String label) {
        return addBinary(content, "video", encoding, label);
    }

    /**
     * 追加文本位置片段（{@code subformat=text}）。
     *
     * @param location 位置描述
     * @param label    标签，可为 null
     * @return 当前实例，支持链式调用
     */
    public NlipMessage addLocationText(String location, String label) {
        return addSubmessage(NlipSubMessage.of(NlipFormat.LOCATION, "text", location, label));
    }

    /**
     * 追加 GPS 位置片段（{@code subformat=gps}）。
     *
     * @param location GPS 坐标描述
     * @param label    标签，可为 null
     * @return 当前实例，支持链式调用
     */
    public NlipMessage addLocationGps(String location, String label) {
        return addSubmessage(NlipSubMessage.of(NlipFormat.LOCATION, "gps", location, label));
    }

    /**
     * 追加错误码片段（{@code subformat=code}）。
     *
     * @param errorCode 错误码
     * @param label     标签，可为 null
     * @return 当前实例，支持链式调用
     */
    public NlipMessage addErrorCode(String errorCode, String label) {
        return addSubmessage(NlipSubMessage.of(NlipFormat.ERROR, "code", errorCode, label));
    }

    /**
     * 追加错误码片段（无标签）。
     *
     * @param errorCode 错误码
     * @return 当前实例，支持链式调用
     */
    public NlipMessage addErrorCode(String errorCode) {
        return addErrorCode(errorCode, null);
    }

    /**
     * 追加错误描述片段（{@code subformat=text}）。
     *
     * @param description 错误描述
     * @param label       标签，可为 null
     * @return 当前实例，支持链式调用
     */
    public NlipMessage addErrorText(String description, String label) {
        return addSubmessage(NlipSubMessage.of(NlipFormat.ERROR, "text", description, label));
    }

    /**
     * 追加错误描述片段（无标签）。
     *
     * @param description 错误描述
     * @return 当前实例，支持链式调用
     */
    public NlipMessage addErrorText(String description) {
        return addErrorText(description, null);
    }

    /**
     * 追加泛化片段。
     *
     * @param content   内容
     * @param subformat 自定义子格式
     * @param label     标签，可为 null
     * @return 当前实例，支持链式调用
     */
    public NlipMessage addGeneric(Object content, String subformat, String label) {
        return addSubmessage(NlipSubMessage.of(NlipFormat.GENERIC, subformat, content, label));
    }

    // ------------------------------------------------------------------
    // 内容提取：对齐参考实现 extract_*
    // ------------------------------------------------------------------

    /**
     * 从主内容提取，语义对齐参考实现 {@code extract_field}。
     *
     * @param format    期望格式（必须相等，大小写无关）
     * @param subformat 期望子格式，null 表示任意
     * @param label     期望标签，null 表示任意
     * @return 命中的内容；不匹配返回 null
     */
    public Object extractField(String format, String subformat, String label) {
        if (!compare(format, this.format, false)) {
            return null;
        }
        if (!compare(subformat, this.subformat, true)) {
            return null;
        }
        if (!compare(label, this.label, true)) {
            return null;
        }
        return content;
    }

    /**
     * 从主内容提取（标签不限）。
     *
     * @param format    期望格式
     * @param subformat 期望子格式，null 表示任意
     * @return 命中的内容；不匹配返回 null
     */
    public Object extractField(String format, String subformat) {
        return extractField(format, subformat, null);
    }

    /**
     * 从主内容提取（子格式与标签不限）。
     *
     * @param format 期望格式
     * @return 命中的内容；不匹配返回 null
     */
    public Object extractField(String format) {
        return extractField(format, null, null);
    }

    /**
     * 提取主内容与全部子报文中命中的字段（顺序：主内容在前，子报文按添加顺序）。
     *
     * @param format    期望格式
     * @param subformat 期望子格式，null 表示任意
     * @param label     期望标签，null 表示任意
     * @return 命中内容列表，永不为 null
     */
    public List<Object> extractFieldList(String format, String subformat, String label) {
        List<Object> values = new ArrayList<>();
        Object main = extractField(format, subformat, label);
        if (null != main) {
            values.add(main);
        }
        if (null != submessages) {
            for (NlipSubMessage item : submessages) {
                Object value = item.extractField(format, subformat, label);
                if (null != value) {
                    values.add(value);
                }
            }
        }
        return values;
    }

    /**
     * 提取主内容与全部子报文中命中的字段（标签不限）。
     *
     * @param format    期望格式
     * @param subformat 期望子格式，null 表示任意
     * @return 命中内容列表，永不为 null
     */
    public List<Object> extractFieldList(String format, String subformat) {
        return extractFieldList(format, subformat, null);
    }

    /**
     * 汇总所有文本片段。
     *
     * @param language  语言子格式，null 表示不限语言
     * @param separator 片段之间的分隔符
     * @return 拼接后的文本；无命中返回 null
     */
    public String extractText(String language, String separator) {
        List<Object> values = extractFieldList(NlipFormat.TEXT.value(), language);
        if (values.isEmpty()) {
            return null;
        }
        String sep = null == separator ? " " : separator;
        StringBuilder builder = new StringBuilder();
        for (Object value : values) {
            if (builder.length() > 0) {
                builder.append(sep);
            }
            builder.append(value);
        }
        return builder.toString();
    }

    /**
     * 汇总所有文本片段（空格分隔）。
     *
     * @param language 语言子格式，null 表示不限语言
     * @return 拼接后的文本；无命中返回 null
     */
    public String extractText(String language) {
        return extractText(language, " ");
    }

    /**
     * 按标签查找子报文。
     *
     * @param label 标签，null 时返回 null
     * @return 命中的子报文；无命中也返回 null
     */
    public NlipSubMessage findLabeledSubmessage(String label) {
        if (null == label || null == submessages) {
            return null;
        }
        for (NlipSubMessage item : submessages) {
            if (compare(item.getLabel(), label, false)) {
                return item;
            }
        }
        return null;
    }

    /**
     * 提取指定用途的令牌（主内容优先，其次子报文，取第一个命中）。
     *
     * @param tokenType 令牌用途子格式，null 表示任意
     * @param label     标签，null 表示任意
     * @return 令牌内容字符串；无命中返回 null
     */
    public String extractToken(String tokenType, String label) {
        List<Object> values = extractFieldList(NlipFormat.TOKEN.value(), tokenType, label);
        if (values.isEmpty() || null == values.get(0)) {
            return null;
        }
        return values.get(0).toString();
    }

    /**
     * 提取指定用途的令牌（标签不限）。
     *
     * @param tokenType 令牌用途子格式
     * @return 令牌内容；无命中返回 null
     */
    public String extractToken(String tokenType) {
        return extractToken(tokenType, null);
    }

    /**
     * 提取会话令牌。
     *
     * @param label 标签，null 表示任意
     * @return 会话令牌；无命中返回 null
     */
    public String extractConversationToken(String label) {
        return extractToken(NlipReserved.CONVERSATION, label);
    }

    /**
     * 提取会话令牌（标签不限）。
     *
     * @return 会话令牌；无命中返回 null
     */
    public String extractConversationToken() {
        return extractConversationToken(null);
    }

    /**
     * 提取鉴权令牌。
     *
     * @param label 标签，null 表示任意
     * @return 鉴权令牌；无命中返回 null
     */
    public String extractAuthenticationToken(String label) {
        return extractToken(NlipReserved.AUTHENTICATION, label);
    }

    /**
     * 提取鉴权令牌（标签不限）。
     *
     * @return 鉴权令牌；无命中返回 null
     */
    public String extractAuthenticationToken() {
        return extractAuthenticationToken(null);
    }

    /**
     * 序列化为 JSON 文本，省略空字段（对齐 {@code model_dump_json(exclude_none=True)}）。
     *
     * @return JSON 文本
     */
    public String toJson() {
        return Json.toJson(this);
    }

    /**
     * 转为 Map（经由 JSON 往返，保持与线上报文一致）。
     *
     * @return 报文 Map
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> toDict() {
        return Json.fromJson(toJson(), LinkedHashMap.class);
    }

    /**
     * 从 JSON 文本解析报文。
     *
     * <p>解析大小写无关（依赖 JSON 实现的属性大小写不敏感配置），
     * 未知字段被忽略，与规范「字段名大小写无关」一致。</p>
     *
     * @param json JSON 文本
     * @return 报文
     */
    public static NlipMessage fromJson(String json) {
        return Json.fromJson(json, NlipMessage.class);
    }

    /**
     * 比较两个字段值，语义对齐参考实现 {@code nlip_compare_string}。
     *
     * <ul>
     *   <li>两者都非 null：大小写无关比较；</li>
     *   <li>{@code matchNone=true}：任一方为 null 即视为匹配；</li>
     *   <li>{@code matchNone=false}：仅当两者同时为 null 才匹配。</li>
     * </ul>
     *
     * @param left      左值
     * @param right     右值
     * @param matchNone null 是否通配
     * @return true 表示匹配
     */
    static boolean compare(Object left, Object right, boolean matchNone) {
        if (null != left && null != right) {
            return String.valueOf(left).trim().equalsIgnoreCase(String.valueOf(right).trim());
        }
        if (matchNone) {
            return true;
        }
        return null == left && null == right;
    }

    // ------------------------------------------------------------------
    // 访问器
    // ------------------------------------------------------------------

    /**
     * 消息类型。
     *
     * @return 消息类型，可能为 null
     */
    public String getMessageType() {
        return messageType;
    }

    /**
     * 设置消息类型。
     *
     * @param messageType 消息类型
     * @return 当前实例，支持链式调用
     */
    public NlipMessage setMessageType(String messageType) {
        this.messageType = messageType;
        return this;
    }

    /**
     * 主内容格式。
     *
     * @return 格式字面量
     */
    public String getFormat() {
        return format;
    }

    /**
     * 设置主内容格式。
     *
     * @param format 格式字面量
     * @return 当前实例，支持链式调用
     */
    public NlipMessage setFormat(String format) {
        this.format = format;
        return this;
    }

    /**
     * 主内容子格式。
     *
     * @return 子格式字面量
     */
    public String getSubformat() {
        return subformat;
    }

    /**
     * 设置主内容子格式。
     *
     * @param subformat 子格式字面量
     * @return 当前实例，支持链式调用
     */
    public NlipMessage setSubformat(String subformat) {
        this.subformat = subformat;
        return this;
    }

    /**
     * 主内容本体。
     *
     * @return 内容
     */
    public Object getContent() {
        return content;
    }

    /**
     * 设置主内容本体。
     *
     * @param content 内容
     * @return 当前实例，支持链式调用
     */
    public NlipMessage setContent(Object content) {
        this.content = content;
        return this;
    }

    /**
     * 主内容标签。
     *
     * @return 标签，可能为 null
     */
    public String getLabel() {
        return label;
    }

    /**
     * 设置主内容标签。
     *
     * @param label 标签
     * @return 当前实例，支持链式调用
     */
    public NlipMessage setLabel(String label) {
        this.label = label;
        return this;
    }

    /**
     * 附加片段列表。
     *
     * @return 片段列表，可能为 null
     */
    public List<NlipSubMessage> getSubmessages() {
        return submessages;
    }

    /**
     * 设置附加片段列表。
     *
     * @param submessages 片段列表
     * @return 当前实例，支持链式调用
     */
    public NlipMessage setSubmessages(List<NlipSubMessage> submessages) {
        this.submessages = submessages;
        return this;
    }

    @Override
    public String toString() {
        return toJson();
    }
}
