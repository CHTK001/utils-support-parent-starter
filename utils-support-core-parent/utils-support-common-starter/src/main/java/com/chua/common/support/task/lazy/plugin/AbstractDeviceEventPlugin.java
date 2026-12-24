package com.chua.common.support.task.lazy.plugin;

import com.chua.common.support.lang.json.Json;
import com.chua.common.support.task.lazy.LazyEventPlugin;
import com.chua.common.support.task.lazy.LazyRecord;
import com.chua.common.support.task.lazy.LazyStandardData;
import com.chua.common.support.task.lazy.LazyTaskContext;
import com.chua.common.support.utils.DigestUtils;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 设备事件插件基类：统一字段别名取值、事件名归一化、时间解析与幂等键兜底。
 *
 * <p>公共口径：</p>
 * <ul>
 *   <li>事件名归一化：去首尾空白、转小写、空白折叠为 {@code _}；</li>
 *   <li>幂等键：优先取显式 {@code idempotencyKey/idempotency_key/externalId/external_id/
 *       eventId/event_id}；全部缺失时取标准字段 JSON 的 SHA-256 摘要，保证同包体重推幂等；</li>
 *   <li>时间：支持毫秒/秒时间戳（数字或数字串）、常见日期时间字符串、ISO 格式与
 *       {@link Date}/{@link Instant}/{@link LocalDateTime} 等对象；无法解析时回落到任务当前时间；</li>
 *   <li>排序：输出由 {@link com.chua.common.support.task.lazy.LazyTask} 按时间戳升序、同时间按到达顺序完成。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.52
 */
public abstract class AbstractDeviceEventPlugin implements LazyEventPlugin {

    /**
     * 秒级时间戳判定上限（绝对值小于该值按秒转毫秒）
     */
    private static final long SECOND_TIMESTAMP_BOUND = 100_000_000_000L;

    /**
     * 连续空白正则
     */
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    /**
     * 本地日期时间格式（按尝试顺序）
     */
    private static final List<DateTimeFormatter> LOCAL_FORMATTERS = List.of(
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS"),
            DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm:ss"),
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"),
            DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
    );

    /**
     * 按候选字段名顺序取首个非空文本。
     *
     * @param data 标准数据
     * @param keys 候选字段名
     * @return 文本或 null
     */
    protected static String firstText(LazyStandardData data, String... keys) {
        return data.getString(keys);
    }

    /**
     * 按候选字段名顺序取首个非 null 原始值。
     *
     * @param data 标准数据
     * @param keys 候选字段名
     * @return 原始值或 null
     */
    protected static Object firstValue(LazyStandardData data, String... keys) {
        if (keys == null) {
            return null;
        }
        for (String key : keys) {
            Object value = data.get(key);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    /**
     * 判断标准数据是否包含任一非空候选字段。
     *
     * @param data 标准数据
     * @param keys 候选字段名
     * @return true 表示至少一个字段存在且非空白
     */
    protected static boolean hasAny(LazyStandardData data, String... keys) {
        if (keys == null) {
            return false;
        }
        for (String key : keys) {
            Object value = data.get(key);
            if (value != null && !String.valueOf(value).trim().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /**
     * 归一化事件名：去首尾空白、转小写、空白折叠为 {@code _}。
     *
     * @param raw 原始事件文本
     * @return 归一化事件名；空值返回 null
     */
    protected static String normalizeEvent(String raw) {
        if (raw == null) {
            return null;
        }
        String value = WHITESPACE.matcher(raw.trim()).replaceAll("_").toLowerCase(Locale.ROOT);
        return value.isEmpty() ? null : value;
    }

    /**
     * 归一化业务对象标识：去首尾空白。
     *
     * @param raw 原始标识
     * @return 标识；空值返回 null
     */
    protected static String normalizeId(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        return value.isEmpty() ? null : value;
    }

    /**
     * 解析幂等键：显式字段优先，缺失时取标准字段 JSON 的 SHA-256 摘要兜底。
     *
     * @param data 标准数据
     * @return 幂等键（非空）
     */
    protected static String resolveIdempotencyKey(LazyStandardData data) {
        String explicit = firstText(data,
                "idempotencyKey", "idempotency_key", "externalId", "external_id", "eventId", "event_id");
        if (explicit != null) {
            return explicit;
        }
        return DigestUtils.sha256(Json.toJson(data.fields()));
    }

    /**
     * 解析事件时间（毫秒）；无法解析或缺失时返回兜底时间。
     *
     * @param value    原始时间值
     * @param fallback 兜底时间（毫秒）
     * @return 毫秒时间戳
     */
    protected static long parseTimestamp(Object value, long fallback) {
        if (value == null) {
            return fallback;
        }
        if (value instanceof Number number) {
            return normalizeEpoch(number.longValue());
        }
        if (value instanceof Date date) {
            return date.getTime();
        }
        if (value instanceof Instant instant) {
            return instant.toEpochMilli();
        }
        if (value instanceof LocalDateTime local) {
            return local.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        }
        if (value instanceof OffsetDateTime offset) {
            return offset.toInstant().toEpochMilli();
        }
        if (value instanceof ZonedDateTime zoned) {
            return zoned.toInstant().toEpochMilli();
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) {
            return fallback;
        }
        try {
            return normalizeEpoch(Long.parseLong(text));
        } catch (NumberFormatException ignored) {
            // 非数字时间戳，继续按日期时间解析
        }
        try {
            return OffsetDateTime.parse(text).toInstant().toEpochMilli();
        } catch (DateTimeParseException ignored) {
            // 非带偏移 ISO 格式
        }
        try {
            return ZonedDateTime.parse(text).toInstant().toEpochMilli();
        } catch (DateTimeParseException ignored) {
            // 非带时区 ISO 格式
        }
        try {
            return Instant.parse(text).toEpochMilli();
        } catch (DateTimeParseException ignored) {
            // 非 UTC ISO 格式
        }
        try {
            LocalDateTime isoLocal = LocalDateTime.parse(text);
            return isoLocal.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        } catch (DateTimeParseException ignored) {
            // 非 ISO 本地日期时间
        }
        for (DateTimeFormatter formatter : LOCAL_FORMATTERS) {
            try {
                LocalDateTime parsed = LocalDateTime.parse(text, formatter);
                return parsed.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
            } catch (DateTimeParseException ignored) {
                // 尝试下一种格式
            }
        }
        return fallback;
    }

    /**
     * 归一化 epoch 时间：绝对值小于 1e11 视为秒并转毫秒，否则视为毫秒原样返回。
     *
     * @param value 原始 epoch 数值
     * @return 毫秒时间戳
     */
    private static long normalizeEpoch(long value) {
        return value > -SECOND_TIMESTAMP_BOUND && value < SECOND_TIMESTAMP_BOUND ? value * 1000L : value;
    }

    /**
     * 构建标准记录（公共字段组装）。
     *
     * @param data     标准数据
     * @param context  任务上下文
     * @param id       业务对象标识
     * @param event    归一化事件名
     * @param source   来源
     * @param rawTime  原始时间值（可为 null）
     * @return 标准记录
     */
    protected LazyRecord buildRecord(LazyStandardData data,
                                     LazyTaskContext context,
                                     String id,
                                     String event,
                                     String source,
                                     Object rawTime) {
        if (id == null) {
            throw new IllegalArgumentException(name() + " 缺少 id");
        }
        if (event == null) {
            throw new IllegalArgumentException(name() + " 缺少 event");
        }
        long timestamp = parseTimestamp(rawTime, context.now());
        return new LazyRecord(id, event, resolveIdempotencyKey(data), timestamp, source, data.fields());
    }
}
