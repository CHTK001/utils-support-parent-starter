package com.chua.common.support.ai.agent;

import java.util.List;
import java.util.Set;

/**
 * Agent 能力路由契约。
 *
 * <p>路由只决定「本轮使用哪个已注册实现」，不创建实例、不改模型、不启动运行时。
 * 调用方把当前 SPI 目录投影成 {@link Candidate}，由实现按必需能力选择：</p>
 *
 * <ul>
 *     <li>显式选择的实现满足全部必需能力 → 保持显式选择；</li>
 *     <li>显式选择不满足且不允许回退 → 返回 {@code null}，由调用方报错；</li>
 *     <li>自动模式或允许回退 → 按候选顺序选第一个可用且满足全部能力的实现。</li>
 * </ul>
 *
 * <p>该契约与 {@link AgentMode#ROUTER} 的子 Agent 委派语义无关：后者是主 Agent 对
 * 子 Agent 的任务分派，本契约是宿主对运行时实现的能力选择。</p>
 *
 * @author CH
 * @since 2026-12-01
 */
public interface AgentRouter {

    /**
     * 一个可路由的运行时投影。
     *
     * @param id        SPI 标识（大小写不敏感）
     * @param available 本机是否具备运行条件
     * @param features  实现声明的能力集
     */
    record Candidate(String id, boolean available, Set<String> features) {

        /**
         * 紧凑构造器：标识必填，能力集防御性拷贝。
         */
        public Candidate {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("候选 Agent 标识不能为空");
            }
            features = features == null ? Set.of() : Set.copyOf(features);
        }
    }

    /**
     * 选择本轮使用的运行时。
     *
     * @param preferred     显式选择的 SPI 标识，{@code null} 表示自动
     * @param required      必需能力，{@code null} 表示无要求
     * @param candidates    当前目录，顺序即自动模式的优先级
     * @param allowFallback 显式选择不满足时是否允许换实现
     * @return 选中的 SPI 标识；没有可用候选时返回 {@code null}
     */
    String select(String preferred, Set<String> required, List<Candidate> candidates, boolean allowFallback);
}
