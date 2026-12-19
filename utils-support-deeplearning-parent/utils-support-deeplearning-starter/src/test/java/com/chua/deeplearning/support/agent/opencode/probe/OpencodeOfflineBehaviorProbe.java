package com.chua.deeplearning.support.agent.opencode.probe;

import com.chua.common.support.ai.agent.AgentRetryConfig;
import com.chua.common.support.ai.agent.AgentStreamEvent;
import com.chua.common.support.ai.memory.InMemoryMemoryStore;
import com.chua.common.support.ai.memory.MemoryConfig;
import com.chua.common.support.ai.memory.MemoryEntry;
import com.chua.common.support.ai.memory.MemoryManager;
import com.chua.common.support.ai.memory.MemoryStore;
import com.chua.common.support.reflection.ReflectUtils;
import com.chua.deeplearning.support.agent.opencode.OpencodeServerAgent;

import java.lang.invoke.MethodHandle;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * opencode-server 适配层行为探针（离线）：记忆注入/回写、重试退避、计划子任务上限。
 *
 * <p>只调用真实的 {@link OpencodeServerAgent} 与 {@link MemoryManager}，不启动 opencode
 * 子进程、不联网、不建数据库；断言全部落在适配层自身可观测的行为上，
 * 用于证明 {@code memory} / {@code retry} / {@code plan-task-limit} 三个能力位不是空声明。</p>
 *
 * <p>运行：{@code java -cp <module target/classes>:<deps> com.chua.deeplearning.support.agent.opencode.probe.OpencodeOfflineBehaviorProbe}</p>
 *
 * @author CH
 */
public final class OpencodeOfflineBehaviorProbe {

    private static int checks;

    private OpencodeOfflineBehaviorProbe() {
    }

    public static void main(String[] args) {
        memoryDisabled();
        memoryInjection();
        memoryWriteBack();
        memoryRelease();
        retryBudget();
        retryBackoffShape();
        planTaskLimit();
        System.out.println("OPENCODE_OFFLINE_BEHAVIOR_PASS checks=" + checks);
    }

    private static void memoryDisabled() {
        try (OpencodeServerAgent agent = new OpencodeServerAgent()) {
            check(agent.getMemoryManager() == null, "未配置记忆时 getMemoryManager 为 null");
            agent.memoryConfig(MemoryConfig.builder().enabled(false).build());
            check(agent.getMemoryManager() == null, "显式 enabled=false 时不创建记忆管理器");
        }
    }

    private static void memoryInjection() {
        TrackedStore store = new TrackedStore();
        try (OpencodeServerAgent agent = new OpencodeServerAgent()) {
            agent.memoryConfig(MemoryConfig.builder().store(store).build());
            MemoryManager manager = agent.getMemoryManager();
            check(manager != null, "配置 store 后创建记忆管理器");
            check(agent.getMemoryManager() == manager, "重复取用复用同一个记忆管理器");

            // MemoryManager.search 是「记忆正文包含关键词」的包含式检索，
            // 因此用短提示词做命中用例，长句做未命中用例。
            manager.save(MemoryEntry.builder().id("m1").type("preference")
                    .content("用户偏好：回答「你好」时先问候再作答").build());

            String hit = preparePrompt(agent, "你好");
            check(hit != null && hit.contains("【相关长期记忆】"), "命中记忆时注入长期记忆段");
            check(hit != null && hit.contains("先问候再作答"), "注入内容来自真实检索结果");
            check(hit != null && hit.endsWith("你好"), "原始输入保留在注入段之后");

            String miss = preparePrompt(agent, "请总结贪心算法");
            check("请总结贪心算法".equals(miss), "未命中记忆时不注入任何前缀");
        }
    }

    private static void memoryWriteBack() {
        TrackedStore store = new TrackedStore();
        try (OpencodeServerAgent agent = new OpencodeServerAgent()) {
            agent.memoryConfig(MemoryConfig.builder().store(store).build());
            MemoryManager manager = agent.getMemoryManager();
            int before = manager.count();
            autoSaveMemory(agent, "什么是二分查找", "在有序数组中每次折半查找");
            check(manager.count() == before + 1, "完成一轮后回写一条记忆");
            List<MemoryEntry> found = manager.search("折半查找", 5);
            check(!found.isEmpty(), "回写内容可被后续检索命中");
            check(found.get(0).content().contains("用户: 什么是二分查找"),
                    "回写正文带用户/助手分隔");
        }
    }

    private static void memoryRelease() {
        // MemoryConfig 注入的存储属于宿主：MemoryManager 的 ownsStore 为 false，
        // 关闭 agent 只释放自建存储，不得关闭宿主借出的实例。
        TrackedStore store = new TrackedStore();
        OpencodeServerAgent agent = new OpencodeServerAgent();
        agent.memoryConfig(MemoryConfig.builder().store(store).build());
        check(agent.getMemoryManager() != null, "关闭前记忆管理器可用");
        agent.close();
        check(store.closes.get() == 0, "关闭 agent 不关闭宿主注入的存储");

        // 未注入存储时由 agent 自己创建 MemoryManager；关闭后运行入口必须直接拒绝，
        // 不再建立会话或启动子进程（closed 短路发生在 ensureSession 之前）。
        OpencodeServerAgent owned = new OpencodeServerAgent();
        owned.memoryConfig(MemoryConfig.builder().build());
        check(owned.getMemoryManager() != null, "自建记忆管理器在关闭前可用");
        owned.close();
        long errors = owned.runStream("你好").filter(event -> event != null
                && event.getType() == AgentStreamEvent.Type.ERROR).count().blockOptional().orElse(0L);
        check(errors == 1L, "关闭后 runStream 只返回一个错误事件，不启动会话");
    }

    private static void retryBudget() {
        try (OpencodeServerAgent agent = new OpencodeServerAgent()) {
            check(!retryable(agent, 0), "默认不重试：attempt=0 不可重试");
            agent.maxRetries(3);
            check(retryable(agent, 0) && retryable(agent, 2), "maxRetries=3 时前 3 次可重试");
            check(!retryable(agent, 3), "maxRetries=3 时第 4 次拒绝重试");
            agent.maxRetries(-1);
            check(retryable(agent, 100), "maxRetries=-1 视为无限重试");
            agent.interrupt();
            check(!retryable(agent, 0), "已请求中断后不再重试");
        }
    }

    private static void retryBackoffShape() {
        try (OpencodeServerAgent agent = new OpencodeServerAgent()) {
            agent.retryBaseDelay(1000);
            agent.retryConfig(AgentRetryConfig.builder()
                    .maxRetries(5).backoffStrategy(AgentRetryConfig.BackoffStrategy.EXPONENTIAL)
                    .baseDelayMillis(1000).maxDelayMillis(30000).build());
            check(retryDelay(agent, 0) == 1000, "指数退避第 1 次等待 = base");
            check(retryDelay(agent, 1) == 2000, "指数退避第 2 次等待 = base*2");
            check(retryDelay(agent, 4) == 16000, "指数退避第 5 次等待 = base*16");
            check(retryDelay(agent, 5) == 30000, "指数退避受 maxDelay 封顶");

            agent.retryBackoff(AgentRetryConfig.BackoffStrategy.FIXED);
            check(retryDelay(agent, 3) == 1000, "固定退避每次等待 = base");

            agent.retryConfig(AgentRetryConfig.builder()
                    .maxRetries(5).backoffStrategy(AgentRetryConfig.BackoffStrategy.LINEAR)
                    .baseDelayMillis(500).maxDelayMillis(30000).build());
            check(retryDelay(agent, 0) == 500, "线性退避第 1 次等待 = base");
            check(retryDelay(agent, 2) == 1500, "线性退避第 3 次等待 = base*3");
            check(!retryable(agent, 5), "retryConfig 同时生效重试次数上限");
        }
    }

    private static void planTaskLimit() {
        try (OpencodeServerAgent agent = new OpencodeServerAgent()) {
            check("做点事".equals(preparePrompt(agent, "做点事")), "未开启计划时不加规划约束");
            agent.plan(true);
            check("做点事".equals(preparePrompt(agent, "做点事")), "计划开启但未设上限时不加规划约束");
            agent.planMaxTask(3);
            String limited = preparePrompt(agent, "做点事");
            check(limited != null && limited.startsWith("【规划约束】本轮计划最多拆分为 3 个子任务。"),
                    "计划上限写入本轮提示约束");
            check(limited != null && limited.endsWith("做点事"), "规划约束不覆盖原始输入");
            agent.plan(false);
            check("做点事".equals(preparePrompt(agent, "做点事")), "关闭计划后不再注入约束");
        }
    }

    // ---- 真实实现上的私有方法调用 ----

    private static String preparePrompt(OpencodeServerAgent agent, String input) {
        MethodHandle handle = ReflectUtils.findMethodHandle(OpencodeServerAgent.class, "preparePrompt",
                String.class, String.class);
        if (handle == null) {
            throw new AssertionError("未找到 preparePrompt(String)");
        }
        try {
            return (String) handle.bindTo(agent).invokeWithArguments(input);
        } catch (Throwable failure) {
            throw new AssertionError("preparePrompt 调用失败: " + failure, failure);
        }
    }

    private static void autoSaveMemory(OpencodeServerAgent agent, String input, String output) {
        MethodHandle handle = ReflectUtils.findMethodHandle(OpencodeServerAgent.class, "autoSaveMemory",
                void.class, String.class, String.class);
        if (handle == null) {
            throw new AssertionError("未找到 autoSaveMemory(String,String)");
        }
        try {
            handle.bindTo(agent).invokeWithArguments(input, output);
        } catch (Throwable failure) {
            throw new AssertionError("autoSaveMemory 调用失败: " + failure, failure);
        }
    }

    private static boolean retryable(OpencodeServerAgent agent, int attempt) {
        MethodHandle handle = ReflectUtils.findMethodHandle(OpencodeServerAgent.class, "retryable",
                boolean.class, int.class);
        if (handle == null) {
            throw new AssertionError("未找到 retryable(int)");
        }
        try {
            return (boolean) handle.bindTo(agent).invokeWithArguments(attempt);
        } catch (Throwable failure) {
            throw new AssertionError("retryable 调用失败: " + failure, failure);
        }
    }

    private static long retryDelay(OpencodeServerAgent agent, int attempt) {
        MethodHandle handle = ReflectUtils.findMethodHandle(OpencodeServerAgent.class, "retryDelayMillis",
                long.class, int.class);
        if (handle == null) {
            throw new AssertionError("未找到 retryDelayMillis(int)");
        }
        try {
            return (long) handle.bindTo(agent).invokeWithArguments(attempt);
        } catch (Throwable failure) {
            throw new AssertionError("retryDelayMillis 调用失败: " + failure, failure);
        }
    }

    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError(label);
        }
        checks++;
        System.out.println("PASS " + label);
    }

    /** 记录 close 次数的宿主存储包装，用来证明释放发生在注入的存储上。 */
    private static final class TrackedStore implements MemoryStore {
        private final InMemoryMemoryStore delegate = new InMemoryMemoryStore(
                MemoryConfig.builder().maxContentLength(Integer.MAX_VALUE).build());
        private final AtomicInteger closes = new AtomicInteger();

        @Override
        public void save(MemoryEntry entry) {
            delegate.save(entry);
        }

        @Override
        public List<MemoryEntry> search(String keyword, int limit) {
            return delegate.search(keyword, limit);
        }

        @Override
        public List<MemoryEntry> listByType(String type, int limit) {
            return delegate.listByType(type, limit);
        }

        @Override
        public List<MemoryEntry> listBySession(String sessionId) {
            return delegate.listBySession(sessionId);
        }

        @Override
        public boolean delete(String id) {
            return delegate.delete(id);
        }

        @Override
        public int count() {
            return delegate.count();
        }

        @Override
        public void backup(String path) {
            delegate.backup(path);
        }

        @Override
        public void restore(String path) {
            delegate.restore(path);
        }

        @Override
        public void close() {
            closes.incrementAndGet();
        }
    }
}
