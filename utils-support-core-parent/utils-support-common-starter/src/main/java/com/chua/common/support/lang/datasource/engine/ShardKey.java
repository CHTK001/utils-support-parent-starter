package com.chua.common.support.lang.datasource.engine;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 分表键：决定逻辑表如何切成物理表。
 *
 * <p>四种粒度全部由本枚举收口，调用方只传枚举与分片值，不拼表名：
 * <ul>
 *   <li>{@link #DAY} —— 按天，默认。物理表后缀 {@code yyyyMMdd}，如 {@code dl_event_20261212}。</li>
 *   <li>{@link #MONTH} —— 按月，后缀 {@code yyyyMM}。</li>
 *   <li>{@link #HOUR} —— 按小时，后缀 {@code yyyyMMddHH}。</li>
 *   <li>{@link #NUMBER} —— 按数值主键区间，{@code shardSize} 为每片行数上限，
 *       后缀为十进制序号 {@code 0, 1, 2…}，如 {@code dl_event_3}。</li>
 * </ul>
 * 时间类分片以本地时区 {@code Asia/Shanghai} 为准，与落库时间戳口径一致；
 * 数值类分片只接受整数键（{@code Number} 或数字字符串），非数值直接拒绝，不猜测。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public enum ShardKey {

    /** 按天分表（默认）。 */
    DAY("yyyyMMdd"),

    /** 按月分表。 */
    MONTH("yyyyMM"),

    /** 按小时分表。 */
    HOUR("yyyyMMddHH"),

    /** 按数值主键区间分表。每片最多 {@code shardSize} 行（由 {@link ShardRule} 给出）。 */
    NUMBER(null);

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private static final DateTimeFormatter DAY_FMT = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter MONTH_FMT = DateTimeFormatter.ofPattern("yyyyMM");
    private static final DateTimeFormatter HOUR_FMT = DateTimeFormatter.ofPattern("yyyyMMddHH");

    private final String pattern;

    ShardKey(String pattern) {
        this.pattern = pattern;
    }

    /**
     * 按名解析（大小写不敏感），null/空回落默认 {@link #DAY}。
     *
     * @param name 配置名，如 day/month/hour/number
     * @return 分表键
     */
    public static ShardKey of(String name) {
        if (name == null || name.isBlank()) {
            return DAY;
        }
        String n = name.trim().toUpperCase(Locale.ROOT);
        for (ShardKey k : values()) {
            if (k.name().equals(n)) {
                return k;
            }
        }
        throw new IllegalArgumentException("未知分表键: " + name + "，可选 DAY/MONTH/HOUR/NUMBER");
    }

    /**
     * 是否时间型分片（DAY/MONTH/HOUR）。
     */
    public boolean isTimeBased() {
        return this != NUMBER;
    }

    /**
     * 把分片值格式化成物理表后缀。
     *
     * @param value 分片键值：时间型为 {@link Instant}/{@link LocalDateTime}/{@link LocalDate}/{@link Date}/时间戳（毫秒）；
     *              数值型为整数。数值型必须先由 {@link #shardIndex(Object, long)} 算出序号再拼后缀，本方法对其不适用。
     * @return 后缀字符串，如 {@code 20261212}
     */
    public String suffix(Object value) {
        if (this == NUMBER) {
            throw new IllegalStateException("NUMBER 分表请用 shardIndex(long, long) 计算片号，不要直接格式化后缀");
        }
        LocalDateTime dt = toLocalDateTime(value);
        return switch (this) {
            case DAY -> dt.format(DAY_FMT);
            case MONTH -> dt.format(MONTH_FMT);
            case HOUR -> dt.format(HOUR_FMT);
            default -> throw new IllegalStateException("未支持的分表键: " + this);
        };
    }

    /**
     * 数值分片序号：{@code floor(value / shardSize)}。负数键同样走向下取整（Java 除法截断会把 -1 算成 0，故单独修正）。
     *
     * @param numericKey 数值主键
     * @param shardSize  每片行数上限，必须为正
     * @return 片号（从 0 起）
     */
    public static long shardIndex(long numericKey, long shardSize) {
        if (shardSize <= 0) {
            throw new IllegalArgumentException("每片行数上限必须为正: " + shardSize);
        }
        long q = numericKey / shardSize;
        if (numericKey % shardSize != 0 && numericKey < 0) {
            q--;
        }
        return q;
    }

    /**
     * 把任意分片值归一成 {@link LocalDateTime}（仅时间型分片可用）。
     */
    public static LocalDateTime toLocalDateTime(Object value) {
        if (value == null) {
            throw new IllegalArgumentException("分片键值不能为空");
        }
        if (value instanceof LocalDateTime ldt) {
            return ldt;
        }
        if (value instanceof LocalDate ld) {
            return ld.atStartOfDay();
        }
        if (value instanceof Instant instant) {
            return LocalDateTime.ofInstant(instant, ZONE);
        }
        if (value instanceof Date date) {
            return LocalDateTime.ofInstant(date.toInstant(), ZONE);
        }
        if (value instanceof java.sql.Timestamp ts) {
            return ts.toLocalDateTime();
        }
        if (value instanceof Number number) {
            if (number.longValue() <= 0) {
                throw new IllegalArgumentException("时间型分片键不能是非正时间戳: " + value);
            }
            return LocalDateTime.ofInstant(Instant.ofEpochMilli(number.longValue()), ZONE);
        }
        String text = String.valueOf(value).trim();
        try {
            return LocalDateTime.parse(text, DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        } catch (Exception ignored) {
            try {
                return LocalDate.parse(text).atStartOfDay();
            } catch (Exception ignored2) {
                // 末次尝试：纯数字时间戳
                try {
                    return LocalDateTime.ofInstant(Instant.ofEpochMilli(Long.parseLong(text)), ZONE);
                } catch (Exception e) {
                    throw new IllegalArgumentException("无法解析时间型分片键: " + value, e);
                }
            }
        }
    }

    /**
     * 按区间枚举本键在 {@code [from, to)} 内命中的全部片后缀（时间型）；数值型不走此路。
     *
     * @param from 区间头（闭）
     * @param to   区间尾（开），null 表示不限
     * @return 后缀列表，按时间升序，去重
     */
    public List<String> suffixesBetween(java.time.LocalDateTime from, java.time.LocalDateTime to) {
        if (!isTimeBased()) {
            throw new IllegalStateException("数值分片没有时间区间，请用 ranges 枚举");
        }
        java.time.LocalDateTime start = from == null ? java.time.LocalDateTime.now(ZONE) : from;
        java.time.LocalDateTime cursor = truncate(start);
        java.time.LocalDateTime end = (to == null ? cursor.plus(1, unit()) : truncate(to));
        if (!end.isAfter(cursor)) {
            end = cursor.plus(1, unit());
        }
        List<String> out = new ArrayList<>();
        String prev = "";
        for (java.time.LocalDateTime c = cursor; c.isBefore(end); c = c.plus(1, unit())) {
            String s = suffix(c);
            if (!s.equals(prev)) {
                out.add(s);
                prev = s;
            }
        }
        return out;
    }

    /**
     * 把时刻截断到本粒度起点。
     */
    public LocalDateTime truncate(LocalDateTime dt) {
        return switch (this) {
            case DAY -> dt.toLocalDate().atStartOfDay();
            case MONTH -> dt.toLocalDate().withDayOfMonth(1).atStartOfDay();
            case HOUR -> dt.truncatedTo(ChronoUnit.HOURS);
            default -> dt;
        };
    }

    private ChronoUnit unit() {
        return switch (this) {
            case DAY -> ChronoUnit.DAYS;
            case MONTH -> ChronoUnit.MONTHS;
            case HOUR -> ChronoUnit.HOURS;
            default -> ChronoUnit.DAYS;
        };
    }

    /**
     * 数值分片键的整数归一：只接受整数值或数字字符串，浮点直接拒绝，避免静默截断改片归属。
     */
    public static long toNumberKey(Object value) {
        if (value == null) {
            throw new IllegalArgumentException("数值分片键不能为空");
        }
        if (value instanceof Number number) {
            double d = number.doubleValue();
            if (d != Math.floor(d)) {
                throw new IllegalArgumentException("数值分片键必须是整数: " + value);
            }
            return number.longValue();
        }
        String text = String.valueOf(value).trim();
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("无法解析数值分片键: " + value + "（须为整数）", e);
        }
    }
}
