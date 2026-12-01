package com.chua.common.support.ai.context;

import com.chua.common.support.ai.agent.AgentCompressionConfig;
import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.memory.MemoryStore;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 上下文压缩配置（轻量，可脱离 Agent 使用）。
 * 与 {@link AgentCompressionConfig} 字段对齐，可互转。
 *
 * @author CH
 * @since 4.0.0.42
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ContextCompressionConfig {

    /** 显式基线存储；null 时仅保存在当前压缩器的内存中。 */
    private MemoryStore memoryStore;

    /**
     * 兼容历史构造器，目录本身不选择文件持久化。
     * @param enabled 是否启用
     * @param threshold 压缩阈值
     * @param deviation 偏差轮数
     * @param client 压缩客户端
     * @param retain 保留消息数
     * @param workspace 兼容的目录标识
     */
    public ContextCompressionConfig(boolean enabled, int threshold, int deviation, ChatClient client,
                                    int retain, String workspace) {
        this(null, enabled, threshold, deviation, client, retain, workspace);
    }

    /**
     * 是否启用
     */
    @Builder.Default
    private boolean enabled = false;

    /**
     * 消息数达到此值触发首次压缩并保存基线
     *
     * Compression阈值
     */
    @Builder.Default
    private int compressionThreshold = 12;

    /**
     * 基线后每 N 轮做偏差纠正
     *
     * Deviation阈值
     */
    @Builder.Default
    private int deviationThreshold = 6;

    /**
     * 压缩用 ChatClient（建议小模型）
     */
    private ChatClient compressionChatClient;

    /**
     * 压缩后保留最近消息数
     *
     * Retainmessages
     */
    @Builder.Default
    private int retainMessages = 6;

    /**
     * 兼容性的工作目录标识；设置目录不会自动启用文件存储
     *
     * Workspace
     */
    @Builder.Default
    private String workspace = ".agent/memory";

    /**
     * From
     * @param agent 方法入参 agent
     * @return 上下文Compression配置 对象
     */
    public static ContextCompressionConfig from(AgentCompressionConfig agent) {
        if (agent == null) {
            return ContextCompressionConfig.builder().build();
        }
        return ContextCompressionConfig.builder()
                .enabled(agent.isEnabled())
                .compressionThreshold(agent.getContextCompressionThreshold())
                .deviationThreshold(agent.getContextDeviationThreshold())
                .compressionChatClient(agent.getCompressionChatClient())
                .retainMessages(agent.getRetainMessages())
                .memoryStore(agent.getMemoryStore())
                .build();
    }

    /**
     * ToAgentConfig
     * @return AgentCompression配置 对象
     */
    public AgentCompressionConfig toAgentConfig() {
        return AgentCompressionConfig.builder()
                .enabled(enabled)
                .contextCompressionThreshold(compressionThreshold)
                .contextDeviationThreshold(deviationThreshold)
                .compressionChatClient(compressionChatClient)
                .retainMessages(retainMessages)
                .memoryStore(memoryStore)
                .build();
    }
}
