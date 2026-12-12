package com.chua.datasource.support.engine.transfer;

import com.chua.common.support.lang.json.Json;
import com.chua.common.support.network.server.transfer.TransferCapability;
import com.chua.common.support.network.server.transfer.TransferConnector;
import com.chua.common.support.network.server.transfer.TransferContext;
import com.chua.common.support.network.server.transfer.TransferFrame;
import com.chua.common.support.spi.annotations.Spi;
import reactor.core.publisher.Flux;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 文件表行转换连接器（SPI 名 {@code file-row}）：在行进/出分段时做结构转换，
 * 供 {@code FileEngine} 的行转换钩子后续处理（清洗、改名、补默认）复用同一契约。
 *
 * <p>转换规则全部由 {@link TransferContext#config()} 驱动，不写死业务字段：</p>
 * <ul>
 *   <li>{@code rename}：{@code "oldCol=newCol,old2=new2"} 列改名（值不变）；</li>
 *   <li>{@code drop}：{@code "col1,col2"} 丢弃列；</li>
 *   <li>{@code defaults}：{@code "col=value,col2=v2"} 缺失时补默认（仅当列不存在或为空白时）。</li>
 * </ul>
 * <p>载荷约定与 {@code HttpTransferConnector} 一致：入参为 JSON 字节（行 Map 的
 * {@code Json.toJson} 结果），出参同为 JSON 字节；非 JSON 字节原样透传，不猜。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("file-row")
public class FileRowTransferConnector implements TransferConnector {

    @Override
    public Flux<TransferFrame> transfer(TransferContext context, Flux<TransferFrame> frames) {
        if (frames == null) {
            return Flux.empty();
        }
        return frames.map(frame -> convert(context, frame));
    }

    @Override
    public TransferCapability capability() {
        return new TransferCapability("file-row", "file-row", "file-row", false, true, false);
    }

    /**
     * 字段驱动的一帧行转换。
     */
    @SuppressWarnings("unchecked")
    private TransferFrame convert(TransferContext context, TransferFrame frame) {
        if (frame == null || frame.payload() == null) {
            return frame;
        }
        Object payload = frame.payload();
        String text;
        if (payload instanceof byte[] bytes) {
            text = new String(bytes, StandardCharsets.UTF_8);
        } else if (payload instanceof String s) {
            text = s;
        } else {
            return frame;
        }
        Map<String, Object> config = context == null || context.config() == null
                ? Map.of() : context.config();
        Map<String, String> rename = parsePairs(String.valueOf(config.getOrDefault("rename", "")));
        java.util.Set<String> drop = parseList(String.valueOf(config.getOrDefault("drop", "")));
        Map<String, String> defaults = parsePairs(String.valueOf(config.getOrDefault("defaults", "")));

        Map<String, Object> row;
        try {
            row = Json.fromJson(text, LinkedHashMap.class);
        } catch (RuntimeException e) {
            // 非 JSON 载荷原样透传，不在本连接器猜格式
            return frame;
        }
        if (row == null) {
            return frame;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            String key = entry.getKey();
            if (drop.contains(key)) {
                continue;
            }
            String target = rename.getOrDefault(key, key);
            out.put(target, entry.getValue());
        }
        for (Map.Entry<String, String> def : defaults.entrySet()) {
            Object current = out.get(def.getKey());
            if (current == null || (current instanceof String s && s.isBlank())) {
                out.put(def.getKey(), def.getValue());
            }
        }
        byte[] body = Json.toJson(out).getBytes(StandardCharsets.UTF_8);
        return new TransferFrame(frame.type(), body, frame.metadata());
    }

    /**
     * 解析 {@code "k=v,k2=v2"} 键值串（空白容忍，坏段跳过）。
     */
    private static Map<String, String> parsePairs(String raw) {
        Map<String, String> out = new LinkedHashMap<>();
        if (raw == null || raw.isBlank()) {
            return out;
        }
        for (String part : raw.split(",")) {
            String trimmed = part.trim();
            int eq = trimmed.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            out.put(trimmed.substring(0, eq).trim(), trimmed.substring(eq + 1).trim());
        }
        return out;
    }

    /**
     * 解析 {@code "a,b,c"} 列表串。
     */
    private static java.util.Set<String> parseList(String raw) {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        if (raw == null || raw.isBlank()) {
            return out;
        }
        for (String part : raw.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                out.add(trimmed);
            }
        }
        return out;
    }
}
