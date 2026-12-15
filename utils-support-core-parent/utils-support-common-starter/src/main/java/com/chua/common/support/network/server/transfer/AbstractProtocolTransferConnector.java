package com.chua.common.support.network.server.transfer;

import com.chua.common.support.lang.json.Json;
import com.chua.common.support.network.client.ClientRequest;
import com.chua.common.support.network.client.ClientResponse;
import com.chua.common.support.network.client.ReactiveHttpClient;
import com.chua.common.support.network.http.HttpHeader;
import com.chua.common.support.network.http.HttpMethod;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 协议转换连接器基类。
 *
 * <p>与 {@link HttpTransferConnector} 共用同一条转发链路（拼 URL、拷贝方法与头、真实发出请求），
 * 差别在于请求发出前与响应还原后各做一次协议转换：输入帧载荷按「源协议」解析，
 * 转换为「目标协议」后转发；目标端响应按「目标协议」解析，再还原为「源协议」输出。
 * 载荷统一为 JSON 字节，无法解析为 JSON 的载荷原样透传，避免把非协议报文改坏。</p>
 *
 * <p>并发度由构造参数控制，未显式给出或非法值回落 {@link HttpTransferConnector#DEFAULT_CONCURRENCY}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
abstract class AbstractProtocolTransferConnector implements TransferConnector {

    /**
     * JSON 内容类型
     */
    protected static final String CONTENT_TYPE_JSON = "application/json";

    /**
     * HTTP 客户端
     */
    private final ReactiveHttpClient client;

    /**
     * 转发并发度
     */
    private final int concurrency;

    /**
     * 默认构造：自建 HTTP 客户端与默认并发度。
     */
    AbstractProtocolTransferConnector() {
        this(ReactiveHttpClient.of(), HttpTransferConnector.DEFAULT_CONCURRENCY);
    }

    /**
     * 指定客户端与并发度构造。
     *
     * @param client      HTTP 客户端
     * @param concurrency 并发度，小于等于 0 时回落 {@link HttpTransferConnector#DEFAULT_CONCURRENCY}
     */
    AbstractProtocolTransferConnector(ReactiveHttpClient client, int concurrency) {
        this.client = client;
        this.concurrency = concurrency > 0 ? concurrency : HttpTransferConnector.DEFAULT_CONCURRENCY;
    }

    @Override
    public Flux<TransferFrame> transfer(TransferContext context, Flux<TransferFrame> frames) {
        return frames
                .filter(frame -> frame != null && frame.type() == TransferFrame.Type.REQUEST)
                .flatMap(frame -> forward(context, frame), concurrency);
    }

    /**
     * 把源协议请求载荷转换为目标协议请求载荷。
     *
     * @param body 源协议 JSON 字节
     * @return 目标协议 JSON 字节；无法识别时原样返回
     */
    protected abstract byte[] transformRequest(byte[] body);

    /**
     * 带 URI 的请求转换入口。
     *
     * <p>部分协议把关键字段放在路径里（如 Gemini 的
     * {@code /v1beta/models/{model}:generateContent}），实现可覆写本方法从 URI 补全模型等信息；
     * 默认委托 {@link #transformRequest(byte[])}。</p>
     *
     * @param body 源协议 JSON 字节
     * @param uri  请求 URI
     * @return 目标协议 JSON 字节
     */
    protected byte[] transformRequest(byte[] body, String uri) {
        return transformRequest(body);
    }

    /**
     * 调整转发目标 URI。
     *
     * <p>当连接器的输入协议与输出协议不在同一路径族时（如 Gemini 的
     * {@code /v1beta/models/{model}:generateContent} 与 Responses 的 {@code /v1/responses}），
     * 实现可覆写本方法把调用方给出的源协议路径改写为目标协议端点。默认原样返回。</p>
     *
     * @param convertedBody 已转换的目标协议请求体
     * @param uri           调用方传入的请求 URI
     * @return 转发使用的 URI
     */
    protected String adjustUri(byte[] convertedBody, String uri) {
        return uri;
    }

    /**
     * 把目标协议响应载荷还原为源协议响应载荷。
     *
     * @param body 目标协议 JSON 字节
     * @return 源协议 JSON 字节；无法识别时原样返回
     */
    protected abstract byte[] transformResponse(byte[] body);

    /**
     * 转发单个请求帧，并把响应帧还原。
     *
     * @param context 传输上下文
     * @param frame   请求帧
     * @return 响应帧
     */
    private Mono<TransferFrame> forward(TransferContext context, TransferFrame frame) {
        return client.executeAsync(toRequest(context, frame)).map(this::toFrame);
    }

    /**
     * 把请求帧构造为目标协议 HTTP 请求。
     *
     * <p>目标地址：优先 {@code ctx.target + uri} 拼接（两者都非空时），
     * 否则取「非空的 uri」或「非空的 target」。</p>
     *
     * @param context 传输上下文
     * @param frame   请求帧
     * @return HTTP 请求
     */
    private ClientRequest toRequest(TransferContext context, TransferFrame frame) {
        String uri = asString(frame.metadata().get("uri"));
        byte[] body = payloadBytes(frame.payload());
        byte[] converted = body != null && body.length > 0 ? transformRequest(body, uri) : null;
        String finalUri = adjustUri(converted, uri);

        String target = context.target();
        String url;
        if (target == null) {
            url = finalUri;
        } else if (finalUri == null) {
            url = target;
        } else {
            url = target + finalUri;
        }

        ClientRequest request = ClientRequest.of(url, parseMethod(frame.metadata().get("method")));
        if (converted != null) {
            request.setBody(converted);
        }

        String contentType = asString(frame.metadata().get("contentType"));
        if (contentType != null && !contentType.isBlank()) {
            request.header("Content-Type", contentType);
        }
        applyHeaders(request, frame.metadata().get("headers"));
        applyHeaders(request, context.config().get("headers"));
        return request;
    }

    /**
     * 把目标端 HTTP 响应还原为源协议响应帧。
     *
     * @param response HTTP 响应
     * @return 响应帧
     */
    private TransferFrame toFrame(ClientResponse response) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("status", Integer.valueOf(response.getStatusCode()));
        String contentType = headerCaseInsensitive(response.getHeaders(), "Content-Type");
        if (contentType != null) {
            metadata.put("contentType", contentType);
        }
        return new TransferFrame(TransferFrame.Type.RESPONSE, transformResponse(response.getBody()), metadata);
    }

    /**
     * 把 JSON 字节解析为可变映射。
     *
     * @param body JSON 字节
     * @return 映射；空载荷或解析失败返回 null
     */
    protected static Map<String, Object> parse(byte[] body) {
        if (body == null || body.length == 0) {
            return null;
        }
        try {
            Map<String, Object> map = Json.fromJson(new String(body, StandardCharsets.UTF_8));
            return map == null || map.isEmpty() ? null : map;
        } catch (Exception ex) {
            return null;
        }
    }

    /**
     * 把映射序列化为 JSON 字节。
     *
     * @param body 映射
     * @return JSON 字节
     */
    protected static byte[] toBytes(Map<String, Object> body) {
        return Json.toJsonByte(body);
    }

    /**
     * 把值规范化为映射列表，非映射元素被丢弃。
     *
     * @param value 原始值
     * @return 映射列表，永不为 null
     */
    protected static List<Map<String, Object>> mapList(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                Map<String, Object> copy = new LinkedHashMap<>();
                map.forEach((key, itemValue) -> copy.put(String.valueOf(key), itemValue));
                result.add(copy);
            }
        }
        return result;
    }

    /**
     * 抽取内容中的纯文本。
     *
     * <p>兼容三种形态：字符串、带 {@code text} 字段的对象、文本块数组
     * （如 {@code [{type:"text",text:"..."}]} / {@code [{type:"output_text",text:"..."}]}）。</p>
     *
     * @param content 内容
     * @return 拼接后的文本，缺失返回空串
     */
    protected static String text(Object content) {
        if (content == null) {
            return "";
        }
        if (content instanceof CharSequence chars) {
            return chars.toString();
        }
        if (content instanceof Map<?, ?> map) {
            return text(map.get("text"));
        }
        if (content instanceof List<?> list) {
            StringBuilder builder = new StringBuilder();
            for (Object item : list) {
                builder.append(text(item));
            }
            return builder.toString();
        }
        return String.valueOf(content);
    }

    /**
     * 从 Chat Completions 响应中抽取首条选择文本。
     *
     * @param source Chat Completions 响应
     * @return 文本，缺失返回空串
     */
    protected static String chatCompletionText(Map<String, Object> source) {
        List<Map<String, Object>> choices = mapList(source.get("choices"));
        if (choices.isEmpty()) {
            return "";
        }
        Map<String, Object> first = choices.get(0);
        Object message = first.get("message");
        if (message instanceof Map<?, ?> map) {
            String content = text(map.get("content"));
            if (!content.isEmpty()) {
                return content;
            }
        }
        return text(first.get("text"));
    }

    /**
     * 从 OpenAI Responses 响应中抽取输出文本。
     *
     * @param source Responses 响应
     * @return 文本，缺失返回空串
     */
    protected static String responsesText(Map<String, Object> source) {
        String top = text(source.get("output_text"));
        if (!top.isEmpty()) {
            return top;
        }
        StringBuilder builder = new StringBuilder();
        for (Map<String, Object> item : mapList(source.get("output"))) {
            if (!item.containsKey("content")) {
                continue;
            }
            for (Map<String, Object> block : mapList(item.get("content"))) {
                String type = asString(block.get("type"));
                if (type == null || "output_text".equals(type) || "text".equals(type)) {
                    builder.append(text(block.get("text")));
                }
            }
        }
        return builder.toString();
    }

    /**
     * 从 Claude Messages 响应中抽取文本块。
     *
     * @param source Claude Messages 响应
     * @return 拼接后的文本，缺失返回空串
     */
    protected static String claudeText(Map<String, Object> source) {
        Object content = source.get("content");
        if (content instanceof CharSequence chars) {
            return chars.toString();
        }
        StringBuilder builder = new StringBuilder();
        for (Map<String, Object> block : mapList(content)) {
            String type = asString(block.get("type"));
            if (type == null || "text".equals(type)) {
                builder.append(text(block.get("text")));
            }
        }
        return builder.toString();
    }

    /**
     * 构造 Responses / Claude 用量映射（{@code input_tokens} / {@code output_tokens}）。
     *
     * @param usage     源用量
     * @param srcInKey  源输入用量字段名
     * @param srcOutKey 源输出用量字段名
     * @return 用量映射（含 {@code total_tokens}）
     */
    protected static Map<String, Object> responsesUsage(Object usage, String srcInKey, String srcOutKey) {
        return usageMap(usage, srcInKey, srcOutKey, "input_tokens", "output_tokens");
    }

    /**
     * 构造 Chat Completions 用量映射（{@code prompt_tokens} / {@code completion_tokens}）。
     *
     * @param usage     源用量
     * @param srcInKey  源输入用量字段名
     * @param srcOutKey 源输出用量字段名
     * @return 用量映射（含 {@code total_tokens}）
     */
    protected static Map<String, Object> chatUsage(Object usage, String srcInKey, String srcOutKey) {
        return usageMap(usage, srcInKey, srcOutKey, "prompt_tokens", "completion_tokens");
    }

    /**
     * 构造 Gemini 用量映射（{@code promptTokenCount} / {@code candidatesTokenCount}）。
     *
     * @param usageMetadata 源用量
     * @param srcInKey      源输入用量字段名
     * @param srcOutKey     源输出用量字段名
     * @return 用量映射（含 {@code totalTokenCount}）
     */
    protected static Map<String, Object> geminiUsage(Object usageMetadata, String srcInKey, String srcOutKey) {
        long in = 0L;
        long out = 0L;
        long total = 0L;
        if (usageMetadata instanceof Map<?, ?> map) {
            in = longValue(map.get(srcInKey));
            out = longValue(map.get(srcOutKey));
            total = longValue(map.get("totalTokenCount"));
        }
        if (total <= 0L) {
            total = in + out;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("promptTokenCount", in);
        result.put("candidatesTokenCount", out);
        result.put("totalTokenCount", total);
        return result;
    }

    /**
     * 从 Gemini 响应中抽取候选文本。
     *
     * @param source Gemini 响应
     * @return 拼接后的文本，缺失返回空串
     */
    protected static String geminiText(Map<String, Object> source) {
        StringBuilder builder = new StringBuilder();
        for (Map<String, Object> candidate : mapList(source.get("candidates"))) {
            Object content = candidate.get("content");
            if (!(content instanceof Map<?, ?> contentMap)) {
                continue;
            }
            for (Map<String, Object> part : mapList(contentMap.get("parts"))) {
                builder.append(text(part.get("text")));
            }
        }
        return builder.toString();
    }

    /**
     * 把源用量转换为目标协议用量。
     *
     * @param usage     源用量
     * @param srcInKey  源输入用量字段名
     * @param srcOutKey 源输出用量字段名
     * @param dstInKey  目标输入用量字段名
     * @param dstOutKey 目标输出用量字段名
     * @return 用量映射
     */
    private static Map<String, Object> usageMap(Object usage, String srcInKey, String srcOutKey,
                                                String dstInKey, String dstOutKey) {
        long in = 0L;
        long out = 0L;
        long total = 0L;
        if (usage instanceof Map<?, ?> map) {
            in = longValue(map.get(srcInKey));
            out = longValue(map.get(srcOutKey));
            total = longValue(map.get("total_tokens"));
        }
        if (total <= 0L) {
            total = in + out;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put(dstInKey, in);
        result.put(dstOutKey, out);
        result.put("total_tokens", total);
        return result;
    }

    /**
     * 构造单条 Chat Completions 消息。
     *
     * @param role    角色
     * @param content 内容
     * @return 消息映射
     */
    protected static Map<String, Object> message(String role, String content) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", role);
        message.put("content", content == null ? "" : content);
        return message;
    }

    /**
     * 构造 OpenAI Responses 输入项。
     *
     * @param role    角色
     * @param content 内容
     * @return 输入项映射
     */
    protected static Map<String, Object> inputItem(String role, String content) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("type", "message");
        item.put("role", role);
        item.put("content", content == null ? "" : content);
        return item;
    }

    /**
     * 对象规范化为字符串键映射。
     *
     * @param value 值
     * @return 新映射；非映射返回空映射
     */
    protected static Map<String, Object> mapValue(Object value) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (value instanceof Map<?, ?> map) {
            map.forEach((key, item) -> result.put(String.valueOf(key), item));
        }
        return result;
    }

    /**
     * Chat Completions 工具定义转 Responses 工具定义。
     *
     * <p>Chat 形状是 {@code {type:"function",function:{name,description,parameters}}}，
     * Responses 形状是扁平的 {@code {type:"function",name,description,parameters}}；
     * 已是扁平形状的条目原样保留（兼容上游直接下发 Responses 形状）。</p>
     *
     * @param tools Chat 工具数组
     * @return Responses 工具数组；空数组表示无工具
     */
    protected static List<Map<String, Object>> responsesToolSpecs(Object tools) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> tool : mapList(tools)) {
            Map<String, Object> function = mapValue(tool.get("function"));
            if (!function.isEmpty()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("type", "function");
                if (function.containsKey("name")) {
                    item.put("name", function.get("name"));
                }
                if (function.containsKey("description")) {
                    item.put("description", function.get("description"));
                }
                if (function.containsKey("parameters")) {
                    item.put("parameters", function.get("parameters"));
                } else if (function.containsKey("input_schema")) {
                    // Claude 工具用 input_schema 描述参数，Responses 用 parameters。
                    item.put("parameters", function.get("input_schema"));
                }
                if (function.containsKey("strict")) {
                    item.put("strict", function.get("strict"));
                }
                result.add(item);
                continue;
            }
            if (tool.containsKey("name")) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("type", "function");
                item.put("name", tool.get("name"));
                if (tool.containsKey("description")) {
                    item.put("description", tool.get("description"));
                }
                if (tool.containsKey("parameters")) {
                    item.put("parameters", tool.get("parameters"));
                } else if (tool.containsKey("input_schema")) {
                    // Claude 工具用 input_schema 描述参数，Responses 用 parameters。
                    item.put("parameters", tool.get("input_schema"));
                }
                if (tool.containsKey("strict")) {
                    item.put("strict", tool.get("strict"));
                }
                result.add(item);
            }
        }
        return result;
    }

    /**
     * Responses 工具定义转 Chat Completions 工具定义。
     *
     * @param tools Responses 工具数组（扁平形状或已嵌套形状）
     * @return Chat 工具数组；空数组表示无工具
     */
    protected static List<Map<String, Object>> chatToolSpecs(Object tools) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> tool : mapList(tools)) {
            Map<String, Object> function = mapValue(tool.get("function"));
            if (!function.isEmpty()) {
                result.add(tool);
                continue;
            }
            if (!tool.containsKey("name")) {
                continue;
            }
            Map<String, Object> nested = new LinkedHashMap<>();
            if (tool.containsKey("name")) {
                nested.put("name", tool.get("name"));
            }
            if (tool.containsKey("description")) {
                nested.put("description", tool.get("description"));
            }
            if (tool.containsKey("parameters")) {
                nested.put("parameters", tool.get("parameters"));
            } else if (tool.containsKey("input_schema")) {
                nested.put("parameters", tool.get("input_schema"));
            }
            if (tool.containsKey("strict")) {
                nested.put("strict", tool.get("strict"));
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("type", "function");
            item.put("function", nested);
            result.add(item);
        }
        return result;
    }

    /**
     * Chat 的 {@code tool_calls} 转 Responses 的 {@code function_call} 输入项。
     *
     * @param toolCalls Chat assistant 消息上的工具调用数组
     * @return Responses 输入项数组
     */
    protected static List<Map<String, Object>> responseFunctionCallItems(Object toolCalls) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> call : mapList(toolCalls)) {
            Map<String, Object> function = mapValue(call.get("function"));
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("type", "function_call");
            String callId = asString(call.get("id"));
            if (callId != null) {
                item.put("call_id", callId);
            }
            if (function.containsKey("name")) {
                item.put("name", function.get("name"));
            }
            item.put("arguments", argumentsJson(function.get("arguments")));
            result.add(item);
        }
        return result;
    }

    /**
     * Responses 输出中的 {@code function_call} 转 Chat 的 {@code tool_calls}。
     *
     * @param output Responses 的 {@code output} 数组
     * @return Chat 工具调用数组；空数组表示没有工具调用
     */
    protected static List<Map<String, Object>> chatToolCallEntries(Object output) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> item : mapList(output)) {
            if (!"function_call".equals(asString(item.get("type")))) {
                continue;
            }
            Map<String, Object> function = new LinkedHashMap<>();
            if (item.containsKey("name")) {
                function.put("name", item.get("name"));
            }
            function.put("arguments", argumentsJson(item.get("arguments")));
            Map<String, Object> call = new LinkedHashMap<>();
            call.put("id", item.get("call_id") != null ? item.get("call_id") : item.get("id"));
            call.put("type", "function");
            call.put("function", function);
            result.add(call);
        }
        return result;
    }

    /**
     * Chat 的 {@code tool_choice} 转 Responses 的 {@code tool_choice}。
     *
     * @param value Chat 侧值（字符串或 {@code {type:"function",function:{name}}}）
     * @return Responses 侧值；无法识别时原样返回
     */
    protected static Object responsesToolChoice(Object value) {
        if (!(value instanceof Map<?, ?>)) {
            return value;
        }
        Map<String, Object> source = mapValue(value);
        Map<String, Object> function = mapValue(source.get("function"));
        Map<String, Object> target = new LinkedHashMap<>();
        target.put("type", "function");
        Object name = function.containsKey("name") ? function.get("name") : source.get("name");
        if (name != null) {
            target.put("name", name);
        }
        return target;
    }

    /**
     * Responses 的 {@code tool_choice} 转 Chat 的 {@code tool_choice}。
     *
     * @param value Responses 侧值（字符串或 {@code {type:"function",name}}）
     * @return Chat 侧值；无法识别时原样返回
     */
    protected static Object chatToolChoice(Object value) {
        if (!(value instanceof Map<?, ?>)) {
            return value;
        }
        Map<String, Object> source = mapValue(value);
        Map<String, Object> function = new LinkedHashMap<>();
        Object name = source.containsKey("name") ? source.get("name") : null;
        if (name != null) {
            function.put("name", name);
        }
        Map<String, Object> target = new LinkedHashMap<>();
        target.put("type", "function");
        target.put("function", function);
        return target;
    }

    /**
     * 工具参数规范化为 JSON 字符串（Responses 的 {@code arguments} 是字符串）。
     *
     * @param value 参数（字符串或对象）
     * @return JSON 字符串
     */
    protected static String argumentsJson(Object value) {
        if (value instanceof CharSequence chars) {
            return chars.toString();
        }
        if (value == null) {
            return "{}";
        }
        return Json.toJson(value);
    }

    /**
     * 对象转长整数。
     *
     * @param value 值
     * @return 长整数值，无法转换返回 0
     */
    protected static long longValue(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof CharSequence chars) {
            try {
                return Long.parseLong(chars.toString().trim());
            } catch (NumberFormatException ignored) {
                return 0L;
            }
        }
        return 0L;
    }

    /**
     * 生成无连字符的随机标识。
     *
     * @return 随机标识
     */
    protected static String randomId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    /**
     * 当前秒级时间戳。
     *
     * @return 秒级时间戳
     */
    protected static long epochSeconds() {
        return System.currentTimeMillis() / 1000L;
    }

    /**
     * 对象转字符串。
     *
     * @param value 值
     * @return 字符串，null 原样返回
     */
    protected static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    /**
     * 大小写不敏感地取响应头。
     *
     * @param header 响应头容器
     * @param name   头名
     * @return 头值；缺失返回 null
     */
    private String headerCaseInsensitive(HttpHeader header, String name) {
        if (header == null) {
            return null;
        }
        String value = header.get(name);
        if (value != null) {
            return value;
        }
        for (Map.Entry<String, String> entry : header.toMap().entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue();
            }
        }
        return null;
    }

    /**
     * 解析请求方法。
     *
     * @param value 方法名
     * @return HTTP 方法，缺省 POST
     */
    private HttpMethod parseMethod(Object value) {
        if (value == null) {
            return HttpMethod.POST;
        }
        String raw = String.valueOf(value);
        // 标准方法名快速匹配（ASCII 大小写不敏感，零分配），未命中才回落 valueOf；缺省仍 POST
        HttpMethod fast = matchConnectorMethod(raw);
        if (fast != null) {
            return fast;
        }
        try {
            return HttpMethod.valueOf(raw.toUpperCase());
        } catch (IllegalArgumentException ex) {
            return HttpMethod.POST;
        }
    }

    private static HttpMethod matchConnectorMethod(String raw) {
        if (raw == null) {
            return null;
        }
        switch (raw.length()) {
            case 3:
                if (matchesAsciiIgnoreCaseConn(raw, "GET")) {
                    return HttpMethod.GET;
                }
                return matchesAsciiIgnoreCaseConn(raw, "PUT") ? HttpMethod.PUT : null;
            case 4:
                if (matchesAsciiIgnoreCaseConn(raw, "POST")) {
                    return HttpMethod.POST;
                }
                if (matchesAsciiIgnoreCaseConn(raw, "HEAD")) {
                    return HttpMethod.HEAD;
                }
                if (matchesAsciiIgnoreCaseConn(raw, "COPY")) {
                    return HttpMethod.COPY;
                }
                if (matchesAsciiIgnoreCaseConn(raw, "MOVE")) {
                    return HttpMethod.MOVE;
                }
                return matchesAsciiIgnoreCaseConn(raw, "LOCK") ? HttpMethod.LOCK : null;
            case 5:
                if (matchesAsciiIgnoreCaseConn(raw, "PATCH")) {
                    return HttpMethod.PATCH;
                }
                return matchesAsciiIgnoreCaseConn(raw, "MKCOL") ? HttpMethod.MKCOL : null;
            case 6:
                if (matchesAsciiIgnoreCaseConn(raw, "DELETE")) {
                    return HttpMethod.DELETE;
                }
                return matchesAsciiIgnoreCaseConn(raw, "UNLOCK") ? HttpMethod.UNLOCK : null;
            case 7:
                return matchesAsciiIgnoreCaseConn(raw, "OPTIONS") ? HttpMethod.OPTIONS : null;
            case 8:
                return matchesAsciiIgnoreCaseConn(raw, "PROPFIND") ? HttpMethod.PROPFIND : null;
            case 9:
                return matchesAsciiIgnoreCaseConn(raw, "PROPPATCH") ? HttpMethod.PROPPATCH : null;
            default:
                return null;
        }
    }

    private static boolean matchesAsciiIgnoreCaseConn(String a, String b) {
        if (a.length() != b.length()) {
            return false;
        }
        for (int i = 0; i < a.length(); i++) {
            char ca = a.charAt(i);
            char cb = b.charAt(i);
            if (ca >= 'a' && ca <= 'z') {
                ca = (char) (ca - 32);
            }
            if (cb >= 'a' && cb <= 'z') {
                cb = (char) (cb - 32);
            }
            if (ca != cb) {
                return false;
            }
        }
        return true;
    }

    /**
     * 载荷转字节。
     *
     * @param payload 载荷
     * @return 字节；非字节/字符串返回 null
     */
    private byte[] payloadBytes(Object payload) {
        if (payload instanceof byte[] bytes) {
            return bytes;
        }
        if (payload instanceof CharSequence chars) {
            return chars.toString().getBytes(StandardCharsets.UTF_8);
        }
        return null;
    }

    /**
     * 拷贝头映射到请求。
     *
     * @param request 请求
     * @param headers 头映射
     */
    private void applyHeaders(ClientRequest request, Object headers) {
        if (headers instanceof Map<?, ?> map) {
            map.forEach((name, value) -> {
                if (name != null && value != null) {
                    request.header(String.valueOf(name), String.valueOf(value));
                }
            });
        }
    }
}
