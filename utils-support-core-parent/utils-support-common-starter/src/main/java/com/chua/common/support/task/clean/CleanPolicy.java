package com.chua.common.support.task.clean;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 清理策略：按「保留时长 + 最大条数」描述可清理的边界，与备份保留策略同口径。
 *
 * <p>三个条件可任选组合，全部为 {@code null} 表示不限（不清）。语义与
 * {@code BackupDirSettings} 的 {@code retention-days} / {@code max-backup-count} 一致：
 * 超过保留天数或超过最大条数的数据属于可清理范围；实现可自行补充
 * {@link #options()} 中的域专属参数（如按容量阈值）。</p>
 *
 * @param retentionDays 保留天数（非正数非法，null 不限）
 * @param maxCount      最大保留条数（非正数非法，null 不限）
 * @param maxBytes      最大保留字节数（非正数非法，null 不限）
 * @param options       域专属参数（可为空，不可变副本）
 * @author CH
 * @since 4.0.0.53
 */
public record CleanPolicy(Integer retentionDays, Integer maxCount, Long maxBytes, Map<String, Object> options) {

    /**
     * 紧凑构造器：校验边界值并冻结附加参数。
     */
    public CleanPolicy {
        if (retentionDays != null && retentionDays < 1) {
            throw new IllegalArgumentException("保留天数必须大于等于 1");
        }
        if (maxCount != null && maxCount < 1) {
            throw new IllegalArgumentException("最大保留条数必须大于等于 1");
        }
        if (maxBytes != null && maxBytes < 1L) {
            throw new IllegalArgumentException("最大保留字节数必须大于等于 1");
        }
        options = options == null || options.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(options));
    }

    /**
     * 不限策略：不清任何数据。
     *
     * @return 空策略
     */
    public static CleanPolicy none() {
        return new CleanPolicy(null, null, null, null);
    }

    /**
     * 按保留天数构造。
     *
     * @param days 保留天数
     * @return 策略
     */
    public static CleanPolicy ofDays(int days) {
        return new CleanPolicy(days, null, null, null);
    }

    /**
     * 按最大条数构造。
     *
     * @param count 最大条数
     * @return 策略
     */
    public static CleanPolicy ofCount(int count) {
        return new CleanPolicy(null, count, null, null);
    }

    /**
     * 按保留天数与最大条数构造（备份保留策略同款组合）。
     *
     * @param days  保留天数，null 不限
     * @param count 最大条数，null 不限
     * @return 策略
     */
    public static CleanPolicy of(Integer days, Integer count) {
        return new CleanPolicy(days, count, null, null);
    }

    /**
     * 读取域专属参数。
     *
     * @param key 参数名
     * @return 参数值，缺失返回 null
     */
    public Object option(String key) {
        return options.get(key);
    }

    /**
     * 是否未设置任何边界。
     *
     * @return 三个边界全为 null 返回 true
     */
    public boolean unlimited() {
        return retentionDays == null && maxCount == null && maxBytes == null;
    }
}
