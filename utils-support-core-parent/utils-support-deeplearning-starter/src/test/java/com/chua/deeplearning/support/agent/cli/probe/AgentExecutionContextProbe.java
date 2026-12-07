package com.chua.deeplearning.support.agent.cli.probe;

import com.chua.common.support.ai.agent.Agent;
import com.chua.common.support.spi.ServiceProvider;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

/**
 * 验证进程内 Agent 实现真的支持跨线程上下文传播。
 *
 * <p>为什么单独验证：`executionContext` 在接口里的默认实现是抛
 * `UnsupportedOperationException`，而 `AgentTaskOrchestrator` 在 PIPELINE / FAN_OUT 时
 * 会无条件调用 `owner.captureExecutionContext()`。任何「声明了 PIPELINE/FAN_OUT 却没实现
 * 上下文传播」的实现都会在编排启动时直接抛异常——这是纯静态检查看不出来的。</p>
 *
 * <p>断言三件事：① 注入后取回的是同一个包装器；② 包装器真的被执行（否则等于没接）；
 * ③ 未注入时返回 identity 而不是抛异常（缺配置不该让编排整体失败）。</p>
 *
 * @author CH
 */
public final class AgentExecutionContextProbe {

    private static int checks;

    public static void main(String[] args) {
        ServiceProvider<Agent> provider = ServiceProvider.of(Agent.class);

        for (String id : new String[]{"opencode-server", "agentscope", "langchain4j",
                "claude-code", "codex-cli"}) {
            Agent agent = provider.getExtension(id);
            if (agent == null) {
                System.out.println("SKIP " + id + " 不在 SPI 索引");
                continue;
            }
            try {
                String persona = "user-" + id;
                AtomicReference<String> propagated = new AtomicReference<>();
                AtomicBoolean wrapped = new AtomicBoolean(false);

                // 注入：把 persona 带进包装后的任务
                UnaryOperator<Runnable> marker = task -> () -> {
                    propagated.set(persona);
                    task.run();
                };
                agent.executionContext(() -> marker);

                UnaryOperator<Runnable> captured = agent.captureExecutionContext();
                check(captured != null, id + " 注入后可取回包装器");
                captured.apply(() -> wrapped.set(true)).run();
                check(wrapped.get(), id + " 包装后的任务确实被执行");
                check(persona.equals(propagated.get()),
                        id + " 上下文真的传播到了任务里（实际=" + propagated.get() + "）");

                // 未注入时应为 identity：任务照跑，且不抛异常
                Agent fresh = provider.getExtension(id);
                UnaryOperator<Runnable> identity = fresh.captureExecutionContext();
                check(identity != null, id + " 未注入时返回非 null 包装器");
                AtomicBoolean ran = new AtomicBoolean(false);
                identity.apply(() -> ran.set(true)).run();
                check(ran.get(), id + " 未注入时任务仍能执行（identity 语义）");
                fresh.close();
            } catch (UnsupportedOperationException e) {
                throw new AssertionError(id + " 未实现 executionContext：" + e.getMessage(), e);
            }
            agent.close();
        }

        System.out.println("AGENT_EXECUTION_CONTEXT_PASS checks=" + checks);
    }

    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError(label);
        }
        checks++;
        System.out.println("PASS " + label);
    }
}