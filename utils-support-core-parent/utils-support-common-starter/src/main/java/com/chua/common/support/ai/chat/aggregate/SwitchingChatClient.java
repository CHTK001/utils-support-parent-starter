package com.chua.common.support.ai.chat.aggregate;

import com.chua.common.support.ai.AiUsage;
import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.ChatCall;
import com.chua.common.support.ai.chat.LocalCapacityException;
import com.chua.common.support.ai.chat.MemberCapacityException;
import com.chua.common.support.ai.chat.ChatClientSetting;
import com.chua.common.support.ai.chat.ChatMessage;
import com.chua.common.support.ai.chat.ChatResponse;
import com.chua.common.support.ai.chat.ChatSyncResponse;
import com.chua.common.support.ai.chat.ChatTool;
import com.chua.common.support.ai.chat.ModelDefinition;
import com.chua.common.support.ai.chat.aggregate.strategy.RouterStrategy;
import com.chua.common.support.ai.skill.SkillManager;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import com.chua.common.support.utils.StringUtils;
import com.chua.common.support.utils.CollectionUtils;

/**
 * 切换型对话客户端基类：管理多个成员客户端，并在每次调用时挑一个转发。
 *
 * <p>本类只负责三件事，全部在内部完成，调用方看不到成员差异：</p>
 * <ol>
 *   <li><b>成员表</b>：{@link #addMember} 登记成员（带标签与权重），支持运行时热替换；</li>
 *   <li><b>配置传播</b>：{@code model / system / history / tools / thinkingEffort …}
 *       一律广播给全部成员，调用方拿到的就是「一个普通的 ChatClient」；</li>
 *   <li><b>选谁</b>：子类覆写 {@link #select}（与 {@link #onSuccess}/{@link #onFailure}
 *       一起构成策略）；本类按「选中 → 执行 → 记结果」的顺序跑完，失败时换下一个，
 *       直到选出成功或成员全部试过。</li>
 * </ol>
 *
 * <p>已提供的实现：</p>
 * <ul>
 *   <li>{@link MultiKeyChatClient}：同一供应商的多个 API Key（按顺序 / 轮换 / 最少使用）；</li>
 *   <li>{@link RouterGroupChatClient}：路由组供应商的成员模型（按智能 / 顺序 / 用完再换 …）。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
public abstract class SwitchingChatClient implements ChatClient {

    /**
     * 成员客户端列表（并发安全，支持热更新）
     */
    private final CopyOnWriteArrayList<SwitchingMember> members = new CopyOnWriteArrayList<>();

    /**
     * 单次请求最多尝试的成员数；默认取成员总数（每个成员都试一遍）
     */
    private int maxAttempts = -1;

    /**
     * 客户端是否已关闭
     */
    private volatile boolean closed = false;

    /** Calls owned by this aggregate, including externally executed SDK calls. */
    private final Set<ChatCall> activeCalls = ConcurrentHashMap.newKeySet();

    /**
     * 成员：标签 + 权重 + 真实客户端 + 累计使用次数
     *
     * @param label  成员标签（Key 摘要 / 供应商:模型），用于日志与冷却记录
     * @param weight 权重（为 0 表示不参与新的分配，仍可接管进行中的请求）
     * @param client 真实客户端
     * @param used   累计被选中次数
     */
    public record SwitchingMember(String label, int weight, ChatClient client, AtomicInteger used) {

        /**
         * 创建一个成员
         *
         * @param label  成员标签
         * @param weight 权重
         * @param client 真实客户端
         * @return 成员
         */
        public static SwitchingMember of(String label, int weight, ChatClient client) {
            return new SwitchingMember(label, weight, client, new AtomicInteger());
        }
    }

    // ======================== 成员管理 ========================

    /**
     * 登记一个成员。
     *
     * @param label  成员标签（日志与冷却记录用）
     * @param weight 权重
     * @param client 真实客户端；为 null 时忽略
     * @return 当前实例，支持链式调用
     */
    public SwitchingChatClient addMember(String label, int weight, ChatClient client) {
        if (client == null) {
            log.warn("[Switching] 忽略空成员 label={}", label);
            return this;
        }
        members.add(SwitchingMember.of(label, weight, client));
        return this;
    }

    /**
     * 批量登记成员（从零开始重建成员表，供热更新使用）。
     *
     * @param list 成员列表
     * @return 当前实例，支持链式调用
     */
    protected SwitchingChatClient resetMembers(List<SwitchingMember> list) {
        members.clear();
        if (list != null) {
            members.addAll(list);
        }
        return this;
    }

    /**
     * 成员快照（只读）。
     *
     * @return 成员列表
     */
    public List<SwitchingMember> members() {
        return List.copyOf(members);
    }

    /**
     * 成员数量。
     *
     * @return 数量
     */
    public int memberCount() {
        return members.size();
    }

    /**
     * 是否没有任何成员。
     *
     * @return true 表示空
     */
    public boolean isEmpty() {
        return members.isEmpty();
    }

    /**
     * 设置单次请求最多尝试的成员数。
     *
     * @param maxAttempts 最大尝试数；小于等于 0 表示全部成员
     */
    public void setMaxAttempts(int maxAttempts) {
        this.maxAttempts = maxAttempts;
    }

    /**
     * 本类名称（日志用）。
     *
     * @return 简短名称
     */
    protected String kind() {
        return getClass().getSimpleName();
    }

    // ======================== 策略钩子 ========================

    /**
     * 从候选里挑一个成员（不含已尝试过的）。
     *
     * @param candidates 本次仍可尝试的成员（已排除本次已试过的）
     * @param prompt     用户输入
     * @param attempt    第几次尝试（从 0 开始）
     * @return 选中的成员；返回 null 表示放弃本次请求
     */
    protected abstract SwitchingMember select(List<SwitchingMember> candidates, String prompt, int attempt);

    /**
     * 一次调用成功后回调（策略据此更新权重、用量、末位时间等）。
     *
     * @param member 成功成员
     * @param prompt 用户输入
     * @param costMs 本次耗时（毫秒）
     */
    protected void onSuccess(SwitchingMember member, String prompt, long costMs) {
    }

    /**
     * 一次调用失败后回调（策略据此记冷却、降级权重等）。
     *
     * @param member 失败成员
     * @param prompt 用户输入
     * @param error  异常
     */
    protected void onFailure(SwitchingMember member, String prompt, Throwable error) {
    }

    /**
     * 一次调用成功后上报用量（token / 成本），供成员限额与智能策略使用。
     *
     * <p>默认空实现（不需要用量的子类不关心）；{@link MultiKeyChatClient} 据此累计每个 Key
     * 的 token 与成本，用于「token 上限」「余额上限」与智能挑选。</p>
     *
     * @param member  成功的成员
     * @param prompt  用户输入
     * @param usage   本次用量（可为 null）
     */
    protected void recordUsage(SwitchingMember member, String prompt, AiUsage usage) {
    }

    /**
     * 选中成员后、发起调用前获取本地准入；返回的句柄在调用结束时归还。
     *
     * <p>默认不限制（返回 null）。{@link MultiKeyChatClient} 用它实现「按 Key 的并发上限」：
     * 取不到名额抛 {@link MemberCapacityException}，基类据此换下一个成员且不计冷却。</p>
     *
     * @param member 选中的成员
     * @return 归还句柄；null 表示无需归还
     * @throws Exception 本地容量不足或获取失败
     */
    protected AutoCloseable enter(SwitchingMember member) throws Exception {
        return null;
    }

    /**
     * 静默关闭准入句柄。
     *
     * @param gate 句柄（可 null）
     */
    protected static void release(AutoCloseable gate) {
        if (gate == null) {
            return;
        }
        try {
            gate.close();
        } catch (Exception ignored) {
            // 归还失败不影响调用结果
        }
    }

    /**
     * 是否把这次失败当作「该成员暂时不可用」。
     *
     * <p>默认：401/403/429/余额/网络等一律算；参数错误（400、invalid_request）这类
     * 换谁都会失败的请求错误不算，避免把整组成员轮流拉黑。子类可覆写。</p>
     *
     * @param error 异常
     * @return true 表示该成员应暂时避开
     */
    protected boolean isMemberUnavailable(Throwable error) {
        if (LocalCapacityException.isLocal(error)) {
            return false;
        }
        String msg = error == null || error.getMessage() == null ? "" : error.getMessage().toLowerCase();
        return !(msg.contains("400") || msg.contains("invalid_request") || msg.contains("invalid parameter"));
    }

    /**
     * 按本类的口径过滤出本次可尝试的成员。
     *
     * @param all 全部成员
     * @return 可尝试成员
     */
    protected List<SwitchingMember> available(List<SwitchingMember> all) {
        List<SwitchingMember> result = new ArrayList<>(all.size());
        for (SwitchingMember m : all) {
            if (m.weight() > 0 && m.client() != null) {
                result.add(m);
            }
        }
        return result;
    }

    // ======================== ChatClient 接口 ========================

    /**
     * 同步对话：按策略挑成员，失败换下一个。
     *
     * @param prompt 用户输入
     * @return 响应文本
     */
    @Override
    public String chatSync(String prompt) {
        ChatSyncResponse response = chatSyncWithResponse(prompt);
        return response == null ? null : response.getText();
    }

    @Override
    public ChatSyncResponse chatSyncWithResponse(String prompt) {
        checkClosed();
        List<SwitchingMember> pending = new ArrayList<>(available(members()));
        if (pending.isEmpty()) {
            throw new IllegalStateException("[" + kind() + "] 没有任何可用成员");
        }
        int limit = maxAttempts > 0 ? Math.min(maxAttempts, pending.size()) : pending.size();
        Throwable last = null;
        for (int attempt = 0; attempt < limit; attempt++) {
            SwitchingMember picked = select(pending, prompt, attempt);
            if (picked == null) {
                break;
            }
            pending.remove(picked);
            picked.used().incrementAndGet();
            long start = System.currentTimeMillis();
            try {
                AutoCloseable gate = enter(picked);
                try {
                    ChatSyncResponse response = picked.client().chatSyncWithResponse(prompt);
                    onSuccess(picked, prompt, System.currentTimeMillis() - start);
                    recordUsage(picked, prompt, response == null ? null : response.getUsage());
                    return response;
                } finally {
                    release(gate);
                }
            } catch (RuntimeException e) {
                last = e;
                if (Thread.currentThread().isInterrupted() || e instanceof java.util.concurrent.CancellationException) {
                    throw e;
                }
                if (MemberCapacityException.isMember(e)) {
                    // 本地容量：换成员，不把上游当失败、也不冷却
                    log.warn("[{}] 成员 {} 本地容量不足，换下一个", kind(), picked.label());
                } else if (isMemberUnavailable(e)) {
                    onFailure(picked, prompt, e);
                }
                log.warn("[{}] 成员 {} 调用失败（第 {} 次），尝试下一个: {}",
                        kind(), picked.label(), attempt + 1, e.getMessage());
            } catch (Exception e) {
                throw new IllegalStateException("[" + kind() + "] 成员本地准入失败", e);
            }
        }
        throw new IllegalStateException("[" + kind() + "] 全部成员调用失败", last);
    }

    /**
     * 流式对话：按策略挑成员；一旦有成员开始输出内容就不再切换。
     *
     * @param prompt   用户输入
     * @param consumer 响应回调
     */
    @Override
    public void chat(String prompt, Consumer<ChatResponse> consumer) {
        chat(prompt, consumer, () -> {
        }, e -> {
            throw new RuntimeException("对话请求失败: " + e.getMessage(), e);
        });
    }

    /**
     * 流式对话（带完成与错误回调）。
     *
     * @param prompt     用户输入
     * @param consumer   响应回调
     * @param onComplete 完成回调
     * @param onError    错误回调
     */
    @Override
    public void chat(String prompt, Consumer<ChatResponse> consumer,
                     Runnable onComplete, Consumer<Throwable> onError) {
        chat(prompt, consumer, onComplete, onError, null);
    }

    @Override
    public void chat(String prompt, Consumer<ChatResponse> consumer,
                     Runnable onComplete, Consumer<Throwable> onError, ChatCall external) {
        checkClosed();
        new StreamInvocation(prompt, consumer, onComplete, onError, external).next(null);
    }

    /** One asynchronous state machine per invocation; method return is never a terminal signal. */
    private final class StreamInvocation {
        private final String prompt;
        private final Consumer<ChatResponse> consumer;
        private final Runnable done;
        private final Consumer<Throwable> failed;
        private final List<SwitchingMember> pending = new ArrayList<>(available(members()));
        private final int attempts = maxAttempts > 0 ? Math.min(maxAttempts, pending.size()) : pending.size();
        private final ChatCall root;
        private int attempted;
        private boolean announced;

        private StreamInvocation(String prompt, Consumer<ChatResponse> consumer, Runnable done,
                                 Consumer<Throwable> failed, ChatCall external) {
            this.prompt = prompt;
            this.consumer = consumer;
            this.done = done;
            this.failed = failed;
            root = trackedCall(SwitchingChatClient.this, error -> { });
            if (external != null) {
                external.onCancel(root::cancel);
            }
        }

        private void next(Throwable last) {
            if (root.isFinished()) {
                return;
            }
            if (!announced && attempts > 0) {
                announced = true;
                try {
                    consumer.accept(ChatResponse.builder().state(ChatResponse.State.START).build());
                } catch (RuntimeException failure) {
                    root.fail(failure);
                    failed.accept(failure);
                    return;
                }
            }
            SwitchingMember picked = null;
            AutoCloseable gate = null;
            while (attempted < attempts) {
                SwitchingMember candidate = select(pending, prompt, attempted++);
                if (candidate == null) {
                    attempted = attempts;
                    break;
                }
                try {
                    AutoCloseable acquired = enter(candidate);
                    picked = candidate;
                    gate = acquired;
                    break;
                } catch (Exception e) {
                    if (MemberCapacityException.isMember(e)) {
                        log.warn("[{}] 成员 {} 本地容量不足，换下一个", kind(), candidate.label());
                        pending.remove(candidate);
                        continue;
                    }
                    if (e instanceof RuntimeException runtime) {
                        throw runtime;
                    }
                    throw new IllegalStateException("获取成员本地准入失败", e);
                }
            }
            if (picked == null) {
                Throwable failure = last != null ? last : new IllegalStateException("[" + kind() + "] 全部成员调用失败");
                root.fail(failure);
                failed.accept(failure);
                return;
            }
            final SwitchingMember chosen = picked;
            final AutoCloseable holdGate = gate;
            pending.remove(picked);
            picked.used().incrementAndGet();
            long start = System.currentTimeMillis();
            AtomicBoolean terminal = new AtomicBoolean();
            AtomicBoolean output = new AtomicBoolean();
            ChatCall attempt = new ChatCall(picked.client(), error -> { });
            root.onCancel(attempt::cancel);
            root.onCancel(() -> release(holdGate));
            Consumer<Throwable> error = failure -> {
                if (!terminal.compareAndSet(false, true) || root.isFinished()) {
                    return;
                }
                attempt.fail(failure);
                if (MemberCapacityException.isMember(failure)) {
                    // 本地容量：换成员，不算上游失败也不冷却
                    if (!output.get() && !LocalCapacityException.isCancellation(failure)) {
                        next(failure);
                        return;
                    }
                } else if (isMemberUnavailable(failure)) {
                    onFailure(chosen, prompt, failure);
                }
                if (!output.get() && !LocalCapacityException.isCancellation(failure)) {
                    next(failure);
                } else {
                    root.fail(failure);
                    failed.accept(failure);
                }
            };
            Runnable complete = () -> {
                if (!terminal.compareAndSet(false, true) || root.isFinished()) {
                    return;
                }
                attempt.close();
                root.close();
                release(holdGate);
                onSuccess(chosen, prompt, System.currentTimeMillis() - start);
                try { consumer.accept(ChatResponse.builder().state(ChatResponse.State.STOP).build()); }
                finally { done.run(); }
            };
            try {
                picked.client().chat(prompt, response -> {
                    if (response == null || terminal.get() || root.isFinished()) {
                        return;
                    }
                    if (response.getState() == ChatResponse.State.ERROR) {
                        error.accept(new IllegalStateException(response.getErrorMessage()));
                    } else if (response.getState() == ChatResponse.State.STOP) {
                        if (!terminal.compareAndSet(false, true)) {
                            return;
                        }
                        attempt.close();
                        root.close();
                        release(holdGate);
                        onSuccess(chosen, prompt, System.currentTimeMillis() - start);
                        recordUsage(chosen, prompt, response.getUsage());
                        try { consumer.accept(response); } finally { done.run(); }
                    } else {
                        if (StringUtils.isNotEmpty(response.getContent())
                                || StringUtils.isNotEmpty(response.getReasoningContent())
                                || StringUtils.isNotEmpty(response.getFullContent())
                                || CollectionUtils.isNotEmpty(response.getToolCalls())
                                || response.getConfirmationRequest() != null || response.getTrace() != null) output.set(true);
                        try {
                            consumer.accept(response);
                        } catch (RuntimeException failure) {
                            error.accept(failure);
                        }
                    }
                }, complete, error, attempt);
            } catch (Throwable failure) { error.accept(failure); }
        }
    }

    /** Native SDK consumers receive the selected concrete member and retain ownership until termination. */
    @Override
    public ChatCall openCall() {
        checkClosed();
        List<SwitchingMember> pending = new ArrayList<>(available(members()));
        int attempts = maxAttempts > 0 ? Math.min(maxAttempts, pending.size()) : pending.size();
        Throwable last = null;
        for (int index = 0; index < attempts; index++) {
            SwitchingMember picked = select(pending, "", index);
            if (picked == null) {
                break;
            }
            pending.remove(picked);
            long start = System.currentTimeMillis();
            try {
                ChatCall nested = picked.client().openCall();
                picked.used().incrementAndGet();
                ChatCall call = trackedCall(nested.client(), failure -> {
                    try { nested.fail(failure); }
                    finally {
                        if (failure == null) {
                            onSuccess(picked, "", System.currentTimeMillis() - start);
                        }
                        else if (isMemberUnavailable(failure)) {
                            onFailure(picked, "", failure);
                        }
                    }
                });
                call.onCancel(nested::cancel);
                return call;
            } catch (RuntimeException failure) {
                last = failure;
                if (LocalCapacityException.isCancellation(failure)) {
                    throw failure;
                }
                if (isMemberUnavailable(failure)) {
                    onFailure(picked, "", failure);
                }
            }
        }
        throw new IllegalStateException("[" + kind() + "] 全部成员调用失败", last);
    }

    private ChatCall trackedCall(ChatClient client, Consumer<Throwable> outcome) {
        ChatCall[] holder = new ChatCall[1];
        ChatCall call = new ChatCall(client, failure -> {
            activeCalls.remove(holder[0]);
            outcome.accept(failure);
        });
        holder[0] = call;
        activeCalls.add(call);
        if (closed) {
            call.cancel();
        }
        return call;
    }

    @Override
    public void cancel() {
        activeCalls.forEach(ChatCall::cancel);
        members.forEach(member -> member.client().cancel());
    }

    @Override
    public ChatClient concurrencyWaitMillis(long waitMillis) {
        return broadcast(client -> client.concurrencyWaitMillis(waitMillis));
    }

    /**
     * 全部成员可用的模型清单（去重保序）。
     *
     * @return 模型列表
     */
    @Override
    public List<ModelDefinition> models() {
        var result = new ArrayList<ModelDefinition>();
        for (SwitchingMember m : members) {
            try {
                List<ModelDefinition> list = m.client().models();
                if (list == null) {
                    continue;
                }
                for (ModelDefinition def : list) {
                    if (def == null) {
                        continue;
                    }
                    String id = def.getId();
                    boolean dup = id != null && result.stream().anyMatch(d -> id.equals(d.getId()));
                    if (!dup) {
                        result.add(def);
                    }
                }
            } catch (Exception e) {
                log.debug("[{}] 读取成员模型失败 {}: {}", kind(), m.label(), e.getMessage());
            }
        }
        return result;
    }

    /**
     * 代表成员（读密钥、地址、模型等单一值时使用）。
     *
     * @return 首个成员；无成员返回 null
     */
    protected ChatClient representative() {
        for (SwitchingMember m : members) {
            if (m.client() != null) {
                return m.client();
            }
        }
        return null;
    }

    @Override
    public ChatClientSetting getSetting() {
        ChatClient rep = representative();
        return rep == null ? null : rep.getSetting();
    }

    @Override
    public String getModel() {
        ChatClient rep = representative();
        return rep == null ? null : rep.getModel();
    }

    @Override
    public String getApiKey() {
        ChatClient rep = representative();
        return rep == null ? null : rep.getApiKey();
    }

    @Override
    public String getBaseUrl() {
        ChatClient rep = representative();
        return rep == null ? null : rep.getBaseUrl();
    }

    // ======================== 配置广播 ========================

    /**
     * 把一项请求级配置广播给全部成员。
     *
     * @param action 配置动作
     * @return 当前实例，支持链式调用
     */
    private SwitchingChatClient broadcast(java.util.function.Consumer<ChatClient> action) {
        for (SwitchingMember m : members) {
            try {
                action.accept(m.client());
            } catch (Exception e) {
                log.debug("[{}] 配置传播失败 {}: {}", kind(), m.label(), e.getMessage());
            }
        }
        return this;
    }

    @Override
    public ChatClient model(String model) {
        /*
         * 默认把模型名广播给每个成员 —— 多 Key 聚合（MultiKey）共用同一个模型，这是对的。
         * 但路由组的成员各自绑定了自己的模型：请求里的模型是「组的名字」，
         * 广播下去会把成员模型覆盖成组名，上游直接 400 invalid chat completions request
         * （2026-11-14 实测：路由组成员全 400，直连同一个成员模型正常）。
         * 需要「成员各用各的模型」的聚合重写 {@link #propagateModel()} 返回 false。
         */
        if (!propagateModel()) {
            return this;
        }
        return broadcast(c -> c.model(model));
    }

    /**
     * 请求级 {@code model(...)} 是否要广播给成员。
     *
     * <p>默认 true（多 Key 聚合共用一个模型）；成员各自绑定模型的聚合（路由组）应返回 false。</p>
     *
     * @return true 表示把模型名下发给成员
     */
    protected boolean propagateModel() {
        return true;
    }

    @Override
    public ChatClient system(String system) {
        return broadcast(c -> c.system(system));
    }

    @Override
    public ChatClient temperature(double temperature) {
        return broadcast(c -> c.temperature(temperature));
    }

    @Override
    public ChatClient maxTokens(int maxTokens) {
        return broadcast(c -> c.maxTokens(maxTokens));
    }

    @Override
    public ChatClient topP(Double topP) {
        return topP == null ? this : broadcast(c -> c.topP(topP));
    }

    @Override
    public ChatClient thinking(boolean thinking) {
        return broadcast(c -> c.thinking(thinking));
    }

    @Override
    public ChatClient thinkingEffort(String effort) {
        return StringUtils.isBlank(effort) ? this : broadcast(c -> c.thinkingEffort(effort));
    }

    @Override
    public ChatClient smartSearch(boolean smartSearch) {
        return broadcast(c -> c.smartSearch(smartSearch));
    }

    @Override
    public ChatClient stream(boolean stream) {
        return broadcast(c -> c.stream(stream));
    }

    @Override
    public ChatClient addImage(String imageUrl) {
        return broadcast(c -> c.addImage(imageUrl));
    }

    @Override
    public ChatClient history(List<ChatMessage> messages) {
        return broadcast(c -> c.history(messages));
    }

    @Override
    public ChatClient tools(List<ChatTool> tools) {
        return CollectionUtils.isEmpty(tools) ? this : broadcast(c -> c.tools(tools));
    }

    @Override
    public ChatClient tool(ChatTool tool) {
        return tool == null ? this : broadcast(c -> c.tool(tool));
    }

    @Override
    public ChatClient toolChoice(String toolChoice) {
        return StringUtils.isBlank(toolChoice) ? this : broadcast(c -> c.toolChoice(toolChoice));
    }

    @Override
    public ChatClient skill(SkillManager skillManager) {
        return skillManager == null ? this : broadcast(c -> c.skill(skillManager));
    }

    @Override
    public ChatClient skillPrompt(String block) {
        return StringUtils.isEmpty(block) ? this : broadcast(c -> c.skillPrompt(block));
    }

    @Override
    public ChatClient extraBody(Map<String, Object> extraBody) {
        return CollectionUtils.isEmpty(extraBody) ? this : broadcast(c -> c.extraBody(extraBody));
    }

    // ======================== 生命周期 ========================

    /**
     * 关闭：标记关闭并关闭全部成员（成员为共享实例时由上层决定是否真的需要关闭）。
     */
    @Override
    public void close() {
        closed = true;
        cancel();
        for (SwitchingMember m : members) {
            try {
                m.client().close();
            } catch (Exception e) {
                log.debug("[{}] 关闭成员失败 {}: {}", kind(), m.label(), e.getMessage());
            }
        }
    }

    /**
     * 关闭校验。
     */
    protected void checkClosed() {
        if (closed) {
            throw new IllegalStateException("[" + kind() + "] 客户端已关闭");
        }
    }

    /**
     * 是否已关闭。
     *
     * @return true 表示已关闭
     */
    public boolean isClosed() {
        return closed;
    }
}
