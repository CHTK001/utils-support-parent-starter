package com.chua.common.support.ai.agent;

import java.util.List;
import java.util.Set;

/**
 * 基于能力集的默认 Agent 路由器。
 *
 * <p>只读视图、无副作用：不实例化 Agent，不调用 {@link Agent#available()}，
 * 一切判断都来自调用方投影的 {@link Candidate}。</p>
 *
 * @author CH
 * @since 2026-12-01
 */
public final class CapabilityAgentRouter implements AgentRouter {

    /**
     * {@inheritDoc}
     */
    @Override
    public String select(String preferred, Set<String> required, List<Candidate> candidates,
                         boolean allowFallback) {
        Set<String> needed = required == null ? Set.of() : Set.copyOf(required);
        List<Candidate> catalog = candidates == null ? List.of() : List.copyOf(candidates);
        boolean explicit = preferred != null && !preferred.isBlank();
        Candidate chosen = explicit ? find(preferred, catalog) : null;

        if (usable(chosen, needed)) {
            return chosen.id();
        }
        if (explicit && !allowFallback) {
            return null;
        }
        for (Candidate candidate : catalog) {
            if (usable(candidate, needed)) {
                return candidate.id();
            }
        }
        return null;
    }

    /**
     * 按标识查找候选，大小写不敏感。
     *
     * @param id       显式标识
     * @param catalog  当前目录
     * @return 匹配的候选，未找到返回 {@code null}
     */
    private static Candidate find(String id, List<Candidate> catalog) {
        String normalized = id.trim();
        for (Candidate candidate : catalog) {
            if (candidate.id().equalsIgnoreCase(normalized)) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * 候选是否可用且覆盖全部所需能力。
     *
     * @param candidate 候选，可为 {@code null}
     * @param needed    必需能力
     * @return 可用返回 {@code true}
     */
    private static boolean usable(Candidate candidate, Set<String> needed) {
        return candidate != null && candidate.available() && candidate.features().containsAll(needed);
    }
}
