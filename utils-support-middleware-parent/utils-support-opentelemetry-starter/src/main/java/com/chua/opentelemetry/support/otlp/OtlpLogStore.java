package com.chua.opentelemetry.support.otlp;

import com.chua.common.support.apm.OtnlQuery;
import com.chua.common.support.utils.StringUtils;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * 进程内日志缓冲：与 OTLP 外发共用同一份记录，供 {@code OtnlEngine.logs()} 就地查询。
 *
 * <p><b>为什么还要留内存一份</b>：OTLP 后端不是必装件（{@code plugin.logger.opentelemetry.endpoint}
 * 常常为空），但「在链路详情里看到这条链路上的日志」必须在没有后端时也成立。因此采集到的
 * 记录先进这个有界缓冲，再异步外发；缓冲满了丢最旧的，绝不阻塞业务线程、不把堆撑爆。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class OtlpLogStore {

    /**
     * 默认容量
     */
    public static final int DEFAULT_CAPACITY = 2000;

    /**
     * 缓冲
     */
    private final Deque<OtlpLogData> records;

    /**
     * 容量
     */
    private final int capacity;

    /**
     * 创建缓冲。
     *
     * @param capacity 容量，{@code <=0} 用默认值
     */
    public OtlpLogStore(int capacity) {
        this.capacity = capacity <= 0 ? DEFAULT_CAPACITY : capacity;
        this.records = new ArrayDeque<>(this.capacity);
    }

    /**
     * 追加一条日志；超出容量时丢弃最旧的。
     *
     * @param log 日志
     */
    public synchronized void add(OtlpLogData log) {
        if (log == null) {
            return;
        }
        while (records.size() >= capacity) {
            records.pollFirst();
        }
        records.addLast(log);
    }

    /**
     * 按查询条件过滤。
     *
     * @param query 查询条件，可为 null（返回全部，最新在前）
     * @return 命中记录（最新在前）
     */
    public synchronized List<OtlpLogData> query(OtnlQuery query) {
        long end = query == null || query.endTime() <= 0 ? System.currentTimeMillis() : query.endTime();
        long start = query == null || query.startTime() <= 0 ? end - 30 * 60_000L : query.startTime();
        String traceId = query == null ? null : query.traceId();
        String service = query == null ? null : query.serviceName();
        String endpoint = query == null ? null : query.endpointName();
        String keyword = query == null ? null : query.keyword();
        List<OtlpLogData> matched = new ArrayList<>();
        // 倒序：最新的日志对排障更有用，前端也默认按时间倒序展示
        var iterator = records.descendingIterator();
        while (iterator.hasNext()) {
            OtlpLogData log = iterator.next();
            if (log.timestamp() < start || log.timestamp() > end) {
                continue;
            }
            if (StringUtils.isNotBlank(traceId) && !traceId.equals(log.traceId())) {
                continue;
            }
            if (StringUtils.isNotBlank(service) && service.equals(log.serviceName()) == false) {
                continue;
            }
            if (StringUtils.isNotBlank(endpoint) && !endpoint.equals(log.endpointName())) {
                continue;
            }
            if (StringUtils.isNotBlank(keyword) && !matches(log, keyword)) {
                continue;
            }
            matched.add(log);
        }
        return matched;
    }

    /**
     * 关键字匹配（正文 / 日志器名 / 级别）。
     *
     * @param log     日志
     * @param keyword 关键字
     * @return 命中返回 true
     */
    private static boolean matches(OtlpLogData log, String keyword) {
        String needle = keyword.toLowerCase();
        if (contains(log.message(), needle) || contains(log.loggerName(), needle) || contains(log.level(), needle)) {
            return true;
        }
        // 异常正文存在 attributes（error.message）里，用户按错误文字搜日志是常态
        for (OtlpLogData.KeyValue kv : log.attributes()) {
            if (kv != null && (contains(kv.key(), needle) || contains(kv.value(), needle))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 忽略大小写的包含判断。
     *
     * @param text   文本
     * @param needle 已小写的关键字
     * @return 命中返回 true
     */
    private static boolean contains(String text, String needle) {
        return text != null && text.toLowerCase().contains(needle);
    }

    /**
     * 当前记录数。
     *
     * @return 记录数
     */
    public synchronized int size() {
        return records.size();
    }

    /**
     * 清空。
     */
    public synchronized void clear() {
        records.clear();
    }
}
