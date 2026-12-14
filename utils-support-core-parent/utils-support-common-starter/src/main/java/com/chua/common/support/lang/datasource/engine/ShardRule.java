package com.chua.common.support.lang.datasource.engine;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 分表配置：逻辑表如何切成物理表，以及读写时按什么键路由。
 *
 * <p>缺省按天分表（{@link ShardKey#DAY}），与数据湖事件日志的默认口径一致。
 * 时间型分片的 {@code column} 是行内的时间列名（写时取该列值定片，读时按区间裁剪）；
 * 数值型分片的 {@code column} 是数值主键列名，{@code shardSize} 为每片行数上限。</p>
 *
 * <p>本配置是纯值对象：不持有数据源、不执行 IO。物理表清单的计算全在
 * {@link #tablesBetween(LocalDateTime, LocalDateTime)} / {@code tablesForNumber} 里，
 * 同一份配置在任何引擎上算出的片清单一致，保证「写进哪张表、读时扫哪几张表」两边对齐。</p>
 *
 * @param logicTable 逻辑表名（如 {@code dl_event}）
 * @param key        分表键，缺省 {@link ShardKey#DAY}
 * @param column     分片列名（时间列或数值主键列）
 * @param shardSize  数值分片每片行数上限，仅 {@link ShardKey#NUMBER} 用到；时间型忽略
 * @param zoneId     时间型分片的时区名，空默认 {@code Asia/Shanghai}（与 {@link ShardKey} 同口径）
 * @author CH
 * @since 4.0.0.52
 */
public record ShardRule(String logicTable, ShardKey key, String column, long shardSize, String zoneId) {

    /** 缺省配置：按天分表，列名 {@code ingest_time}。 */
    public ShardRule {
        if (logicTable == null || logicTable.isBlank()) {
            throw new IllegalArgumentException("逻辑表名不能为空");
        }
        if (key == null) {
            key = ShardKey.DAY;
        }
        if (column == null || column.isBlank()) {
            column = "ingest_time";
        }
        if (zoneId == null || zoneId.isBlank()) {
            zoneId = "Asia/Shanghai";
        }
        if (key == ShardKey.NUMBER && shardSize <= 0) {
            throw new IllegalArgumentException("数值分片每片行数上限必须为正: " + shardSize);
        }
    }

    /** 按天分表的缺省配置。 */
    public static ShardRule daily(String logicTable, String column) {
        return new ShardRule(logicTable, ShardKey.DAY, column, 0, "Asia/Shanghai");
    }

    /**
     * 给定分片值对应的物理表名（时间型直接格式化后缀，数值型算片号）。
     *
     * @param value 分片键值（时间值或整数键值）
     * @return 物理表名 {@code logicTable + "_" + suffix}
     */
    public String tableNameOf(Object value) {
        if (key == ShardKey.NUMBER) {
            long idx = ShardKey.shardIndex(ShardKey.toNumberKey(value), shardSize);
            return logicTable + "_" + numberSuffix(idx);
        }
        return logicTable + "_" + key.suffix(value);
    }

    /**
     * 数值片号到物理表后缀的映射：非负片直接用十进制，负片用 n+绝对值。
     * 物理表名必须是合法标识符，{@code logic_-1} 会被 {@code SqlName.check} 拒绝；
     * 负片号因此编码为 {@code n1} 等形式，与非负片一一对应、可逆。
     *
     * @param idx 片号（负数键向下取整得到）
     * @return 合法标识符后缀
     */
    public static String numberSuffix(long idx) {
        return idx < 0 ? "n" + (-idx) : Long.toString(idx);
    }

    /**
     * 物理表后缀反解数值片号；非数值分片后缀返回 null。
     *
     * @param suffix 物理表后缀（如 {@code 3} 或 {@code n1}）
     * @return 片号，后缀不合法时返回 null
     */
    public static Long parseNumberSuffix(String suffix) {
        if (suffix == null || suffix.isBlank()) {
            return null;
        }
        try {
            if ((suffix.charAt(0) == 'n' || suffix.charAt(0) == 'N') && suffix.length() > 1) {
                return -Long.parseLong(suffix.substring(1));
            }
            return Long.parseLong(suffix);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 时间区间内命中的物理表（时间型专用）。
     *
     * @param from 区间头（闭），null 表示不限左端（取当前片）
     * @param to   区间尾（开），null 表示不限右端（取当前片）
     * @return 按时间升序的物理表清单；数值型调用抛 {@link IllegalStateException}
     */
    public List<ShardTable> tablesBetween(LocalDateTime from, LocalDateTime to) {
        if (!key.isTimeBased()) {
            throw new IllegalStateException("数值分片请用 tablesForNumberRange");
        }
        List<String> suffixes = key.suffixesBetween(from, to);
        java.util.List<ShardTable> out = new java.util.ArrayList<>(suffixes.size());
        for (String suffix : suffixes) {
            LocalDateTime start = parseSuffix(suffix);
            LocalDateTime end = nextBoundary(start);
            out.add(new ShardTable(logicTable + "_" + suffix, suffix, start, end, null, null));
        }
        return List.copyOf(out);
    }

    /**
     * 数值区间内命中的物理表（数值型专用，闭开区间）。
     *
     * @param from 区间头（闭）
     * @param to   区间尾（开），null 表示不限
     * @return 按片号升序的物理表清单；时间型调用抛 {@link IllegalStateException}
     */
    public List<ShardTable> tablesForNumberRange(Long from, Long to) {
        if (key != ShardKey.NUMBER) {
            throw new IllegalStateException("时间型分片请用 tablesBetween");
        }
        long lo = from == null ? Long.MIN_VALUE / Math.max(1L, shardSize) : ShardKey.shardIndex(from, shardSize);
        long hi;
        if (to == null) {
            hi = lo;
        } else {
            // to 为开区间：to 落在某片内时该片仍要扫（片内 [lo, hi) 可能部分命中）
            long last = to - 1;
            hi = ShardKey.shardIndex(Math.max(last, from == null ? 0L : from), shardSize);
        }
        java.util.List<ShardTable> out = new java.util.ArrayList<>();
        for (long idx = lo; idx <= hi; idx++) {
            long numFrom = idx * shardSize;
            long numTo = numFrom + shardSize;
            out.add(new ShardTable(logicTable + "_" + numberSuffix(idx), numberSuffix(idx), null, null, numFrom, numTo));
        }
        return List.copyOf(out);
    }

    /**
     * 从后缀反推区间头（时间型）。
     */
    private LocalDateTime parseSuffix(String suffix) {
        return switch (key) {
            case DAY -> java.time.LocalDate.parse(suffix, java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd")).atStartOfDay();
            case MONTH -> java.time.LocalDate.parse(suffix + "01", java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd")).atStartOfDay();
            case HOUR -> java.time.LocalDateTime.parse(suffix, java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHH"));
            default -> throw new IllegalStateException("数值分片没有时间后缀: " + suffix);
        };
    }

    /** 区间尾（开）：头 + 一个粒度。 */
    private LocalDateTime nextBoundary(LocalDateTime start) {
        return switch (key) {
            case DAY -> start.plusDays(1);
            case MONTH -> start.plusMonths(1);
            case HOUR -> start.plusHours(1);
            default -> start;
        };
    }
}
