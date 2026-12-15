package com.chua.affinity.support;

import com.chua.common.support.concurrent.threadflow.ThreadAffinityProvider;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;
import net.openhft.affinity.Affinity;
import net.openhft.affinity.IAffinity;

import java.util.BitSet;

/**
 * 基于三方 OpenHFT {@code net.openhft:affinity} 的线程 CPU 亲和实现（别名 {@code openhft}）。
 *
 * <p>跨平台系统调用完全下沉三方：Windows {@code WindowsJNAAffinity}、Linux
 * {@code LinuxJNAAffinity}（含 macOS / Solaris 实现）均由该库的 JNA 层提供，
 * 本模块只做契约适配——编号归一化、bind 前保存当前掩码、unbind 时原样恢复。
 * 不自写 FFM / JNI，避免为每个平台（及 JDK 版本）重维护一遍原生调用。</p>
 *
 * <p>恢复语义不用三方的 {@code Affinity.resetToBaseAffinity()}：它回的是进程基线
 * 掩码（{@code AffinityLock.BASE_AFFINITY}，类加载时的进程掩码），不是本线程
 * bind 前的掩码。嵌套任务或宿主预绑核场景下会冲掉外层绑定，故本实现用
 * {@link ThreadLocal} 按线程保存 bind 前的 {@link BitSet}，成对进出。</p>
 *
 * <p>失败语义：三方不可用（{@code impl} 为 {@code NullAffinity} 或 JNA 未就绪）、
 * 编号越界、系统调用抛错时只记录日志并返回 {@code false}，不向上抛异常打断任务；
 * {@code ThreadFlow} 据此降级为不绑核。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("openhft")
public class OpenHftThreadAffinityProvider implements ThreadAffinityProvider {

    /**
     * 当前线程 bind 前的掩码（线程内单例，bind/unbind 成对进出）。
     */
    private static final ThreadLocal<BitSet> SAVED = new ThreadLocal<>();

    /**
     * 能力探测结果缓存：-1 未探测，0 不可用，1 可用。
     */
    private static volatile int AVAILABLE = -1;

    /**
     * 能力是否可用：三方实现非空实现且 JNA 已就绪。
     *
     * @return 可用返回 {@code true}
     */
    @Override
    public boolean available() {
        int cached = AVAILABLE;
        if (cached >= 0) {
            return cached == 1;
        }
        synchronized (OpenHftThreadAffinityProvider.class) {
            if (AVAILABLE >= 0) {
                return AVAILABLE == 1;
            }
            AVAILABLE = probe() ? 1 : 0;
            return AVAILABLE == 1;
        }
    }

    /**
     * 把当前线程绑定到给定的逻辑 CPU 集合。
     *
     * @param cpus 逻辑 CPU 编号数组（从 0 开始）；空数组、负数、越界直接返回 {@code false}
     * @return 绑定成功返回 {@code true}
     */
    @Override
    public boolean bindCurrent(int[] cpus) {
        if (cpus == null || cpus.length == 0 || !available()) {
            return false;
        }
        int[] sorted = normalize(cpus, Runtime.getRuntime().availableProcessors());
        if (sorted.length == 0) {
            return false;
        }
        try {
            BitSet previous = Affinity.getAffinity();
            BitSet target = new BitSet();
            for (int cpu : sorted) {
                target.set(cpu);
            }
            Affinity.setAffinity(target);
            // 回读校验：设置后掩码应恰好等于目标集合（接口无失败返回值时以回读为准）
            if (!target.equals(Affinity.getAffinity())) {
                log.warn("绑核回读不一致（平台 {}，目标 {}，实际 {}），按未绑核处理",
                        System.getProperty("os.name"), target, Affinity.getAffinity());
                return false;
            }
            SAVED.set(previous);
            return true;
        } catch (Throwable e) {
            log.warn("绑核失败（平台 {}，cpus {}）：{}", System.getProperty("os.name"),
                    java.util.Arrays.toString(sorted), e.toString());
            return false;
        }
    }

    /**
     * 解除当前线程的绑定，恢复 bind 前的掩码。
     *
     * @return 解绑成功返回 {@code true}；从未绑核返回 {@code false}
     */
    @Override
    public boolean unbindCurrent() {
        BitSet saved = SAVED.get();
        if (saved == null) {
            return false;
        }
        SAVED.remove();
        if (!available()) {
            return false;
        }
        try {
            Affinity.setAffinity((BitSet) saved.clone());
            boolean restored = saved.equals(Affinity.getAffinity());
            if (!restored) {
                log.warn("解绑恢复不一致（平台 {}，期望 {}，实际 {}），掩码保持现状",
                        System.getProperty("os.name"), saved, Affinity.getAffinity());
            }
            return restored;
        } catch (Throwable e) {
            log.warn("解绑恢复异常（平台 {}）：{}", System.getProperty("os.name"), e.toString());
            return false;
        }
    }

    /**
     * 探测三方实现是否可用（只做一次，结果缓存）。
     */
    private boolean probe() {
        try {
            IAffinity impl = Affinity.getAffinityImpl();
            boolean usable = impl != null
                    && !"net.openhft.affinity.impl.NullAffinity".equals(impl.getClass().getName())
                    && Affinity.isJNAAvailable();
            if (usable) {
                log.debug("CPU 亲和可用：实现 {}，平台 {}", impl.getClass().getName(),
                        System.getProperty("os.name"));
            } else {
                log.debug("CPU 亲和不可用：实现 {}，jnaAvailable={}，平台 {}",
                        impl == null ? "null" : impl.getClass().getName(),
                        Affinity.isJNAAvailable(), System.getProperty("os.name"));
            }
            return usable;
        } catch (Throwable e) {
            log.debug("CPU 亲和不可用：三方探测失败：{}", e.toString());
            return false;
        }
    }

    /**
     * 编号归一化：剔除负数与越界（>= processorCount），去重升序。
     *
     * @param cpus           原始编号（可为 {@code null}）
     * @param processorCount 逻辑处理器数（上界，含）
     * @return 去重升序的编号数组，空集表示无有效编号
     */
    static int[] normalize(int[] cpus, int processorCount) {
        if (cpus == null || processorCount <= 0) {
            return new int[0];
        }
        java.util.TreeSet<Integer> set = new java.util.TreeSet<>();
        for (int cpu : cpus) {
            if (cpu >= 0 && cpu < processorCount) {
                set.add(cpu);
            }
        }
        int[] result = new int[set.size()];
        int index = 0;
        for (Integer cpu : set) {
            result[index++] = cpu;
        }
        return result;
    }
}
