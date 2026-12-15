package com.chua.common.support.concurrent.threadflow;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import lombok.extern.slf4j.Slf4j;

/**
 * 系统属性 CPU 亲和配置实现（{@code sysprop}）。
 *
 * <p>读取系统属性 {@link CpuAffinityProvider#PROPERTY_NAME}，格式为逗号分隔的
 * 逻辑 CPU 编号，例如 {@code -Dchua.threadflow.cpus=0,2,4} 或 {@code "0, 2, 4"}
 * （允许空格）。未配置、为空、全部非法（负数 / 非数字）时返回空集，表示不绑核。</p>
 *
 * <p>本实现只做纯解析，不调任何系统调用；真正的绑核动作在
 * {@code utils-support-affinity-starter}（extra-parent）的 OpenHFT 实现里。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("sysprop")
public class SystemPropertyCpuAffinityProvider implements CpuAffinityProvider {

    /**
     * 解析系统属性中的逻辑 CPU 编号集合。
     *
     * <p>每次调用实时读取系统属性（运维改 {@code -D} 后需重启进程生效；
     * 进程内 {@code System.setProperty} 改动即时可见，便于测试与热调）。
     * 解析本身只做字符串切分，成本可忽略，不做缓存。</p>
     *
     * @return 去重升序的逻辑 CPU 编号数组；未配置或全部非法时为空数组
     */
    @Override
    public int[] cpus() {
        return parse(System.getProperty(PROPERTY_NAME));
    }

    /**
     * 解析逗号分隔的 CPU 编号文本。
     *
     * @param raw 配置原文（可为 {@code null}）
     * @return 去重升序的编号数组，非法段自动跳过
     */
    static int[] parse(String raw) {
        if (StringUtils.isBlank(raw)) {
            return new int[0];
        }
        java.util.TreeSet<Integer> set = new java.util.TreeSet<>();
        for (String part : raw.split(",")) {
            String token = part.trim();
            if (token.isEmpty()) {
                continue;
            }
            try {
                int cpu = Integer.parseInt(token);
                if (cpu < 0) {
                    log.warn("忽略非法的 CPU 编号 {}（来自 {}={}）", cpu, PROPERTY_NAME, raw);
                    continue;
                }
                set.add(cpu);
            } catch (NumberFormatException e) {
                log.warn("忽略无法解析的 CPU 编号段 \"{}\"（来自 {}={}）", token, PROPERTY_NAME, raw);
            }
        }
        int[] result = new int[set.size()];
        int i = 0;
        for (Integer cpu : set) {
            result[i++] = cpu;
        }
        return result;
    }
}
