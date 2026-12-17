package com.chua.captcha.verify;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 进程内图形验证码答案存储（默认实现，单实例部署够用）。
 *
 * <p>带 TTL 与容量上限：写入前先清理过期项，超上限时按最早过期项淘汰，
 * 避免登录入口被刷出无限增长的内存表。多实例部署时必须换成共享存储实现
 * （宿主提供 {@link CaptchaCodeStore} Bean 即可覆盖）。</p>
 *
 * @author CH
 * @since 4.0.0
 */
public class MemoryCaptchaCodeStore implements CaptchaCodeStore {

    /** 默认容量上限 */
    public static final int DEFAULT_CAPACITY = 4096;

    private final Map<String, Entry> codes = new ConcurrentHashMap<>();

    private final int capacity;

    /**
     * 用默认容量构造。
     */
    public MemoryCaptchaCodeStore() {
        this(DEFAULT_CAPACITY);
    }

    /**
     * 指定容量上限。
     *
     * @param capacity 容量上限（小于 1 时取默认值）
     */
    public MemoryCaptchaCodeStore(int capacity) {
        this.capacity = capacity < 1 ? DEFAULT_CAPACITY : capacity;
    }

    @Override
    public void save(String key, String code, long ttlMillis) {
        if (key == null || key.isEmpty() || code == null) {
            return;
        }
        purgeExpired();
        if (codes.size() >= capacity) {
            evictEarliest();
        }
        long expireAt = ttlMillis > 0 ? System.currentTimeMillis() + ttlMillis : Long.MAX_VALUE;
        codes.put(key, new Entry(code, expireAt));
    }

    @Override
    public String get(String key) {
        if (key == null) {
            return null;
        }
        Entry entry = codes.get(key);
        if (entry == null) {
            return null;
        }
        if (entry.expired()) {
            codes.remove(key);
            return null;
        }
        return entry.code;
    }

    @Override
    public void remove(String key) {
        if (key != null) {
            codes.remove(key);
        }
    }

    /**
     * 当前保存的条数（诊断/测试用）。
     *
     * @return 条数
     */
    public int size() {
        purgeExpired();
        return codes.size();
    }

    private void purgeExpired() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, Entry>> iterator = codes.entrySet().iterator();
        while (iterator.hasNext()) {
            if (iterator.next().getValue().expireAt <= now) {
                iterator.remove();
            }
        }
    }

    private void evictEarliest() {
        String earliestKey = null;
        long earliest = Long.MAX_VALUE;
        for (Map.Entry<String, Entry> entry : codes.entrySet()) {
            if (entry.getValue().expireAt < earliest) {
                earliest = entry.getValue().expireAt;
                earliestKey = entry.getKey();
            }
        }
        if (earliestKey != null) {
            codes.remove(earliestKey);
        }
    }

    /**
     * 存储项。
     *
     * @param code     答案
     * @param expireAt 过期时刻（毫秒时间戳）
     */
    private record Entry(String code, long expireAt) {

        /**
         * 是否已过期。
         *
         * @return 过期返回 true
         */
        boolean expired() {
            return expireAt <= System.currentTimeMillis();
        }
    }
}
