package com.chua.common.support.osgi;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * OSGI 启动器按 id 持有者。
 * <p>
 * OSGI 支持按 {@code id} 多实例：每个 id 对应一个 {@link OsgiLauncher} 实例，
 * 全部实例以 {@code Map<id, 启动器>} 存储。缺省 id 为 {@code default}
 * （{@link OsgiLauncher#DEFAULT_ID}），无参入口全部回落默认实例，保持旧单例口径兼容。
 * </p>
 * <p>
 * 同一个 id 只允许创建一个实例：{@link #register(String, OsgiLauncher)} 用
 * {@code putIfAbsent} 原子认领，首个认领者生效，重复认领响亮抛 {@link IllegalStateException}，
 * 不静默覆盖既有实例。释放（{@link #clear(String)} / {@link #clear(String, OsgiLauncher)}）
 * 按实例身份条件删除，避免迟到的停止把后来重新认领的实例误删。
 * </p>
 *
 * @author CH
 * @since 4.0.0.42
 */
public class OsgiLauncherHolder {

    /**
     * id → 启动器实例。ConcurrentHashMap 保证多实例并发认领/释放安全。
     */
    private static final Map<String, OsgiLauncher> INSTANCES = new ConcurrentHashMap<>();

    /**
     * 创建 osgilauncherholder 实例
     */
    private OsgiLauncherHolder() {}

    /**
     * 归一化实例 id：空或纯空白回落 {@link OsgiLauncher#DEFAULT_ID}。
     *
     * @param id 原始 id，可为 {@code null}
     * @return 归一化后的实例 id
     */
    static String normalizeId(String id) {
        return OsgiLauncher.normalizeId(id);
    }

    /**
     * 以启动器自身的 {@link OsgiLauncher#getId()} 认领其 id（常规入口）。
     *
     * @param launcher OSGI 启动器，不能为 {@code null}
     * @return 已认领的启动器（即传入实例）
     * @throws IllegalArgumentException 启动器为 {@code null} 时抛出
     * @throws IllegalStateException 该 id 已有实例（非同一实例）时抛出
     */
    public static OsgiLauncher register(OsgiLauncher launcher) {
        if (launcher == null) {
            throw new IllegalArgumentException("OSGI 启动器不能为 null");
        }
        return register(launcher.getId(), launcher);
    }

    /**
     * 认领指定 id 的启动器实例。
     * <p>
     * 同 id 已有同一实例时幂等返回；同 id 已有其它实例时抛错，不覆盖。
     * </p>
     *
     * @param id       实例 id，空回落 {@link OsgiLauncher#DEFAULT_ID}
     * @param launcher OSGI 启动器，不能为 {@code null}
     * @return 已认领的启动器（即传入实例）
     * @throws IllegalArgumentException 启动器为 {@code null} 时抛出
     * @throws IllegalStateException 该 id 已有实例（非同一实例）时抛出
     */
    public static OsgiLauncher register(String id, OsgiLauncher launcher) {
        if (launcher == null) {
            throw new IllegalArgumentException("OSGI 启动器不能为 null");
        }
        String key = normalizeId(id);
        OsgiLauncher existing = INSTANCES.putIfAbsent(key, launcher);
        if (existing == null || existing == launcher) {
            return launcher;
        }
        throw new IllegalStateException("OSGI 启动器 id=" + key + " 已有实例，同一 id 只允许创建一个实例"
                + "（已有: " + existing.getClass().getName() + "，拒绝: " + launcher.getClass().getName() + "）");
    }

    /**
     * 把启动器登记到其自身 id 下。
     * <p>
     * 旧单例口径的别名：{@link #setInstance(OsgiLauncher)} 登记到 {@code default}，
     * 本方法按启动器自己的 {@link OsgiLauncher#getId()} 登记，多实例实现应优先用本方法。
     * 同 id 已有其它实例时抛错，不覆盖。
     * </p>
     *
     * @param launcher OSGI 启动器，不能为 {@code null}
     * @deprecated 请用 {@link #register(OsgiLauncher)}。
     */
    @Deprecated(since = "4.0.0.52")
    public static void setInstance(OsgiLauncher launcher) {
        register(launcher);
    }

    /**
     * 把启动器登记到指定 id 下。
     *
     * @param id       实例 id，空回落 {@link OsgiLauncher#DEFAULT_ID}
     * @param launcher OSGI 启动器，不能为 {@code null}
     * @throws IllegalArgumentException 启动器为 {@code null} 时抛出
     * @throws IllegalStateException 该 id 已有实例（非同一实例）时抛出
     */
    public static void set(String id, OsgiLauncher launcher) {
        register(id, launcher);
    }

    /**
     * 获取默认实例（{@link OsgiLauncher#DEFAULT_ID}）。
     *
     * @return 默认启动器，未注册时返回 {@code null}
     */
    public static OsgiLauncher getInstance() {
        return get(OsgiLauncher.DEFAULT_ID);
    }

    /**
     * 按 id 获取启动器实例。
     *
     * @param id 实例 id，空回落 {@link OsgiLauncher#DEFAULT_ID}
     * @return 对应启动器，未注册时返回 {@code null}
     */
    public static OsgiLauncher get(String id) {
        return INSTANCES.get(normalizeId(id));
    }

    /**
     * 获取默认实例，未注册时抛出异常。
     *
     * @return 默认启动器
     * @throws IllegalStateException 默认实例尚未注册时抛出
     */
    public static OsgiLauncher requireInstance() {
        return require(OsgiLauncher.DEFAULT_ID);
    }

    /**
     * 按 id 获取启动器实例，未注册时抛出异常。
     *
     * @param id 实例 id，空回落 {@link OsgiLauncher#DEFAULT_ID}
     * @return 对应启动器
     * @throws IllegalStateException 该 id 尚未注册时抛出
     */
    public static OsgiLauncher require(String id) {
        String key = normalizeId(id);
        OsgiLauncher launcher = INSTANCES.get(key);
        if (launcher == null) {
            throw new IllegalStateException("OSGI 启动器尚未启动，无法获取实例（id=" + key + "）");
        }
        return launcher;
    }

    /**
     * 当前已注册的全部实例 id（只读快照）。
     *
     * @return id 集合，无实例时返回空集合
     */
    public static Set<String> ids() {
        return Collections.unmodifiableSet(Set.copyOf(INSTANCES.keySet()));
    }

    /**
     * 当前已注册的全部实例（只读快照）。
     *
     * @return id → 启动器映射，无实例时返回空映射
     */
    public static Map<String, OsgiLauncher> getAll() {
        return Collections.unmodifiableMap(Map.copyOf(INSTANCES));
    }

    /**
     * 默认实例是否已激活。
     *
     * @return 已激活返回 true
     */
    public static boolean isActive() {
        return isActive(OsgiLauncher.DEFAULT_ID);
    }

    /**
     * 指定 id 的启动器是否已激活。
     *
     * @param id 实例 id，空回落 {@link OsgiLauncher#DEFAULT_ID}
     * @return 已激活返回 true（未注册或未激活返回 false）
     */
    public static boolean isActive(String id) {
        OsgiLauncher launcher = INSTANCES.get(normalizeId(id));
        return launcher != null && launcher.isActive();
    }

    /**
     * 清除默认实例（通常在框架停止时调用）。
     */
    public static void clear() {
        clear(OsgiLauncher.DEFAULT_ID);
    }

    /**
     * 清除指定 id 的实例（通常在框架停止时调用）。
     *
     * @param id 实例 id，空回落 {@link OsgiLauncher#DEFAULT_ID}
     */
    public static void clear(String id) {
        INSTANCES.remove(normalizeId(id));
    }

    /**
     * 仅当指定 id 当前登记的正是该实例时才清除。
     * <p>
     * 供启动器自身停止/启动失败时释放：实例身份不匹配（已被后来者重新认领）时不删，
     * 避免迟到的清理误删新实例。
     * </p>
     *
     * @param id       实例 id，空回落 {@link OsgiLauncher#DEFAULT_ID}
     * @param launcher 期望清除的启动器实例，可为 {@code null}
     * @return 实际清除了返回 true
     */
    public static boolean clear(String id, OsgiLauncher launcher) {
        if (launcher == null) {
            return false;
        }
        return INSTANCES.remove(normalizeId(id), launcher);
    }

    /**
     * 清除全部已注册实例。
     */
    public static void clearAll() {
        INSTANCES.clear();
    }
}
