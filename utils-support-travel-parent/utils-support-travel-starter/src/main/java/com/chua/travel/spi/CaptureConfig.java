package com.chua.travel.spi;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 变更捕获配置。
 *
 * @param jdbcUrl    源库连接串（Redis 等实现按 URL 形态解析）
 * @param username   用户名（可空）
 * @param password   密码（可空）
 * @param tables     订阅的表（{@code 库.表} 或裸表名；空表示整库）
 * @param fromPosition 起始位点（空表示从当前位点）
 * @param ttlMillis  记录默认过期时长（毫秒，0 表示不过期）
 * @param options    实现专属参数（不可变副本）
 * @author CH
 * @since 4.0.0.53
 */
public record CaptureConfig(String jdbcUrl, String username, String password, Set<String> tables,
                            String fromPosition, long ttlMillis, Map<String, Object> options) {

    /**
     * 紧凑构造器：集合与参数不可变。
     */
    public CaptureConfig {
        tables = tables == null ? Set.of() : Set.copyOf(tables);
        options = options == null || options.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(options));
        username = username == null ? "" : username;
        password = password == null ? "" : password;
        fromPosition = fromPosition == null ? "" : fromPosition;
        if (ttlMillis < 0) {
            ttlMillis = 0L;
        }
    }

    /**
     * 构造配置。
     *
     * @param jdbcUrl  连接串
     * @param username 用户名
     * @param password 密码
     * @param tables   订阅表
     * @return 配置
     */
    public static CaptureConfig of(String jdbcUrl, String username, String password, Set<String> tables) {
        return new CaptureConfig(jdbcUrl, username, password, tables, "", 0L, Map.of());
    }
}
