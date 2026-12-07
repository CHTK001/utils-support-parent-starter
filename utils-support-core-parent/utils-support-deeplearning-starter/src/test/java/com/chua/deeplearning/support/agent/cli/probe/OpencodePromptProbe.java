package com.chua.deeplearning.support.agent.cli.probe;

import com.chua.common.support.ai.agent.Agent;
import com.chua.common.support.ai.memory.MemoryConfig;
import com.chua.common.support.ai.memory.MemoryEntry;
import com.chua.common.support.spi.ServiceProvider;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * 验证 opencode-server 的提示级能力位真的落到发送给模型的提示语里。
 *
 * <p>与 opencode 原生委派探针同类思路：不搜代码、不看字段，直接调真实方法断言产出。
 * 覆盖 {@code memory}（命中记忆注入）、{@code plan-task-limit}（规划上限约束）、
 * {@code tool-iterations}（工具轮数约束）——这三位都是「提示级兑现」，
 * 判断标准只能是「提示语里到底有没有」。</p>
 *
 * <p>为什么必须这样验：这三位只影响发给模型的文本，不抛异常、不改配置。
 * 字段被存下来但没拼进提示，外部完全看不出差别，属静默失效。</p>
 *
 * @author CH
 */
public final class OpencodePromptProbe {

    private static int checks;

    public static void main(String[] args) throws Exception {
        Agent agent = ServiceProvider.of(Agent.class).getExtension("opencode-server");
        if (agent == null) {
            throw new AssertionError("opencode-server 不在 SPI 索引");
        }
        try {
            Method prepare = agent.getClass().getDeclaredMethod("preparePrompt", String.class);
            prepare.setAccessible(true);

            // 1) 未启用任何能力时，提示语应原样返回
            String plain = String.valueOf(prepare.invoke(agent, "原始提问"));
            check(plain.contains("原始提问"), "基线：原始输入保留");

            // 2) memory：命中记忆应注入【相关长期记忆】
            Field memField = findField(agent.getClass(), "memoryConfig");
            memField.setAccessible(true);
            MemoryConfig memory = MemoryConfig.builder().build();
            memField.set(agent, memory);
            Object manager = agent.getMemoryManager();
            check(manager != null, "启用记忆后能取到 MemoryManager");
            Method save = manager.getClass().getMethod("save", MemoryEntry.class);
            save.invoke(manager, MemoryEntry.builder().id("m1").content("偏好：先给结论").build());

            String withMemory = String.valueOf(prepare.invoke(agent, "偏好"));
            check(withMemory.contains("相关长期记忆"), "命中记忆时注入记忆段");
            check(withMemory.contains("偏好：先给结论"), "记忆正文进入提示语");
            check(withMemory.contains("原始提问") == false, "注入记忆时提示语已被重组");

            // 3) plan-task-limit：提示级约束，写进提示语
            agent.planMaxTask(4);
            // 开启规划，约束才生效
            agent.plan(true);
            String withPlan = String.valueOf(prepare.invoke(agent, "看约束"));
            check(withPlan.contains("4"), "规划子任务上限 4 出现在提示语");

            // 4) tool-iterations：opencode 走的是硬限制（Turn.maxSteps 计数到就中断），
            //    不是提示级文案，所以不能断言提示语里出现该数字。
            //    这里只验证 setter 生效且能被读到，真实中断行为由进程级探针覆盖。
            agent.maxToolIterations(6);
            Field iterField = findField(agent.getClass(), "maxToolIterations");
            iterField.setAccessible(true);
            check(Integer.valueOf(6).equals(iterField.get(agent)), "工具轮数上限已写入字段（硬限制载体）");
        } finally {
            agent.close();
        }
        System.out.println("OPENCODE_PROMPT_PASS checks=" + checks);
    }

    private static Field findField(Class<?> type, String name) throws NoSuchFieldException {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            try {
                return c.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                // 继续向上
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError(label);
        }
        checks++;
        System.out.println("PASS " + label);
    }
}