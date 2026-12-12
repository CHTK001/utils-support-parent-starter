package com.chua.support.support.client;

import java.util.concurrent.atomic.AtomicReference;

/**
 * 单个对象的持有槽：当前版本 + 当前实例的原子组合，替换时整体换入。
 *
 * <p>版本与实例是同一代的，必须一起可见——拆开的两个 volatile 会让读者拿到
 * “新版本号 + 旧实例”的错配组合。本类用一个不可变 {@link Snapshot} 原子引用
 * 保证两者同时切换，读路径无锁。</p>
 */
public final class SupportObjectHolder {

    /**
     * 一代对象快照：版本号 + 实例 + 构建该实例的标记器类加载器（供关闭时释放）。
     *
     * @param version 当前服务端版本，尚未建对象为 0
     * @param instance 当前对象实例，未建为 null
     * @param classLoader 构建实例的类加载器（脚本类加载器），无则为 null
     */
    public record Snapshot(long version, Object instance, ClassLoader classLoader) {

        /** 空快照（版本 0、无实例）。 */
        public static final Snapshot EMPTY = new Snapshot(0, null, null);
    }

    private final String objectId;
    private final AtomicReference<Snapshot> current = new AtomicReference<>(Snapshot.EMPTY);

    /**
     * 构造。
     *
     * @param objectId 对象标识
     */
    public SupportObjectHolder(String objectId) {
        if (objectId == null || objectId.isBlank()) {
            throw new IllegalArgumentException("objectId 不能为空");
        }
        this.objectId = objectId.trim();
    }

    /**
     * 对象标识。
     *
     * @return 标识
     */
    public String objectId() {
        return objectId;
    }

    /**
     * 当前快照。
     *
     * @return 快照（永不为 null，初始为 {@link Snapshot#EMPTY}）
     */
    public Snapshot snapshot() {
        return current.get();
    }

    /**
     * 当前版本号（无对象为 0）。
     *
     * @return 版本号
     */
    public long version() {
        return current.get().version();
    }

    /**
     * 当前实例（可为 null 表示尚未建）。
     *
     * @return 实例
     */
    public Object get() {
        return current.get().instance();
    }

    /**
     * 按期望类型取实例，建对象失败或类型不符返回 null（不抛 ClassCast）。
     *
     * @param type 期望类型
     * @param <T>  类型参数
     * @return 实例或 null
     */
    @SuppressWarnings("unchecked")
    public <T> T getAs(Class<T> type) {
        Object instance = current.get().instance();
        return type != null && type.isInstance(instance) ? (T) instance : null;
    }

    /**
     * 原子换入一代新对象：仅当目标版本大于当前版本时成功。
     *
     * @param next 新快照（version 必须大于当前）
     * @return 换入成功返回 true；版本不大于当前（重复或回放）返回 false 且不改动
     */
    public boolean replaceIfNewer(Snapshot next) {
        if (next == null) {
            return false;
        }
        while (true) {
            Snapshot prev = current.get();
            if (next.version() <= prev.version()) {
                return false;
            }
            if (current.compareAndSet(prev, next)) {
                return true;
            }
        }
    }

    /**
     * 以期望的上一代版本为前提换入新一代（客户端原子替换专用）。
     *
     * <p>返回被替换掉的旧快照供调用方关闭旧实例；版本不符（竞态下已被更新到
     * 更新的版本，或回放）返回 {@code null} 且不改动，调用方应关掉刚建的新实例。</p>
     *
     * @param expectedVersion 期望的当前版本号
     * @param next 新快照（version 必须大于 expectedVersion）
     * @return 被替换的旧快照；不满足前提返回 {@code null}
     */
    public Snapshot replaceFrom(long expectedVersion, Snapshot next) {
        if (next == null || next.version() <= expectedVersion) {
            return null;
        }
        while (true) {
            Snapshot prev = current.get();
            if (prev.version() != expectedVersion) {
                return null;
            }
            if (current.compareAndSet(prev, next)) {
                return prev;
            }
        }
    }

    /**
     * 清空（关停时用：版本归零、实例摘除）。
     */
    public void clear() {
        current.set(Snapshot.EMPTY);
    }
}
