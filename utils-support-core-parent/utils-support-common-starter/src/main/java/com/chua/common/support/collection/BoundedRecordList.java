package com.chua.common.support.collection;

import com.chua.common.support.collection.wrap.Wraps;

import java.util.Collections;
import java.util.Iterator;
import java.util.List;

/**
 * 有界线程安全记录列表 — 定长「最近 N 条」历史窗口。
 *
 * <p>存储复用 {@link CircularCollection}（定长数组 + 头指针，单次追加 O(1)，
 * 容量满时淘汰最旧一条），本类只负责并发互斥与快照语义：</p>
 * <ul>
 *   <li>{@link #add(Object)} 原子追加，返回本次被淘汰的记录（未触发淘汰返回 {@code null}），
 *       调用方可在同一把锁内把被淘汰项从旁路索引（如 id → 记录 的 Map）里摘掉；</li>
 *   <li>{@link #tail(int)} / {@link #snapshot()} 返回不可变快照，迭代期间并发追加不影响结果，
 *       也不会抛 {@code ConcurrentModificationException}；</li>
 *   <li>{@link #iterator()} 基于快照，语义与 JDK 集合一致。</li>
 * </ul>
 *
 * <h3>使用场景</h3>
 * <ul>
 *   <li><strong>进程内监控/APM 记录</strong> — 传输、文件、日志、Span 等事件只保留最近 N 条，
 *       供 {@code /metrics} 或运维命令分页/取尾部查看，旧记录自动淘汰。</li>
 *   <li><strong>环形日志缓冲</strong> — 替代「{@code Collections.synchronizedList} + {@code size() > N 就 remove(0)}」，
 *       后者在 ArrayList 上是 O(n) 位移，且遍历时仍需额外加锁。</li>
 *   <li><strong>最近操作轨迹</strong> — 保留最近 N 次调用/请求的参数摘要，用于故障复现。</li>
 * </ul>
 *
 * <h3>使用示例</h3>
 * <pre>{@code
 * BoundedRecordList<Record> history = new BoundedRecordList<>(3);
 * history.add(new Record("a"));
 * history.add(new Record("b"));
 * history.add(new Record("c"));
 * Record evicted = history.add(new Record("d")); // 淘汰 "a"，返回它
 * history.tail(2);     // [c, d]（不可变快照）
 * history.snapshot();  // [b, c, d]
 * }</pre>
 *
 * <p>与 {@link DefaultBoundedCollection} / {@link CircularCollection} 的分工：
 * 那两者是完整 {@code Collection} 语义（可 remove/retainAll、可配 {@link OverflowPolicy}），
 * 线程不安全；本类只做「追加 + 快照」这一种记录窗口用途，自带互斥，不实现 {@code Collection}。</p>
 *
 * @param <T> 记录类型
 * @author CH
 * @since 4.0.0.42
 * @see CircularCollection
 * @see BoundedCollection
 * @see OverflowPolicy
 */
public class BoundedRecordList<T> implements Iterable<T> {

    /**
     * 定长存储（最早 -> 最新顺序）
     */
    private final CircularCollection<T> delegate;

    /**
     * 创建有界记录列表。
     *
     * @param maxSize 最大记录数，必须大于 0
     * @throws IllegalArgumentException 如果 maxSize 小于等于 0
     */
    public BoundedRecordList(int maxSize) {
        if (maxSize <= 0) {
            throw new IllegalArgumentException("容量必须大于 0");
        }
        this.delegate = CircularCollection.of(maxSize, OverflowPolicy.EVICT_ELDEST);
    }

    /**
     * 原子追加一条记录；容量已满时淘汰最旧一条。
     *
     * @param record 记录，{@code null} 直接忽略
     * @return 本次被淘汰的最旧记录；未触发淘汰返回 {@code null}
     */
    public synchronized T add(T record) {
        if (record == null) {
            return null;
        }
        delegate.add(record);
        return delegate.lastEvicted();
    }

    /**
     * 获取容量（最大记录数）。
     *
     * @return 容量
     */
    public int capacity() {
        return delegate.capacity();
    }

    /**
     * 当前记录数。
     *
     * @return 记录数
     */
    public synchronized int size() {
        return delegate.size();
    }

    /**
     * 原子清空。
     */
    public synchronized void clear() {
        delegate.clear();
    }

    /**
     * 获取最后 n 条记录（最早 -> 最新），返回不可变快照。
     *
     * @param n 条数，小于等于 0 时返回空列表
     * @return 尾部记录的不可变快照
     */
    public synchronized List<T> tail(int n) {
        int size = delegate.size();
        if (n <= 0 || size == 0) {
            return Collections.emptyList();
        }
        int skip = Math.max(0, size - n);
        List<T> result = Wraps.list(Math.min(n, size));
        int index = 0;
        for (T record : delegate) {
            if (index++ < skip) {
                continue;
            }
            result.add(record);
        }
        return Collections.unmodifiableList(result);
    }

    /**
     * 获取全部记录的不可变快照（最早 -> 最新）。
     *
     * @return 记录快照
     */
    public synchronized List<T> snapshot() {
        List<T> result = Wraps.list(delegate.size());
        for (T record : delegate) {
            result.add(record);
        }
        return Collections.unmodifiableList(result);
    }

    /**
     * 不可变迭代器（基于快照）。
     */
    @Override
    public Iterator<T> iterator() {
        return snapshot().iterator();
    }

    /**
     * 状态描述。
     */
    @Override
    public String toString() {
        return String.format("BoundedRecordList[size=%d, capacity=%d]", size(), capacity());
    }
}
