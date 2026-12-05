package com.chua.deeplearning.support.agentscope.probe;

import com.chua.common.support.ai.agent.Agent;
import com.chua.common.support.ai.agent.AgentDefinition;
import com.chua.common.support.ai.agent.AgentMode;
import com.chua.common.support.ai.agent.AgentResponse;
import com.chua.common.support.ai.agent.AgentRoutingTrace;
import com.chua.common.support.ai.agent.AgentStreamEvent;
import com.chua.common.support.ai.agent.RouterAgent;
import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.ChatClientSetting;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 真模型链路探针（记录型客户端）：
 * - router：agentscope 单实例 ROUTER，断言子 Agent 客户端确实被调用；
 * - chain：RouterAgent 链式，断言 B 收到的 prompt 等于 A 的输出。
 *
 * <p>只从环境变量取凭据，不回显 key：SCNET_EXAMPLE_API_KEY / BASE_URL / MODEL / PROVIDER。</p>
 */
public final class LiveAgentProbe {

    private LiveAgentProbe() {
    }

    public static void main(String[] args) {
        String key = System.getenv("SCNET_EXAMPLE_API_KEY");
        if (key == null || key.isBlank() || "REPLACE_ME".equals(key)) {
            System.out.println("==== SKIP SCNET_EXAMPLE_API_KEY missing or placeholder");
            return;
        }
        String baseUrl = env("SCNET_EXAMPLE_BASE_URL", "https://api.openai.com/v1");
        String model = env("SCNET_EXAMPLE_MODEL", "gpt-4o-mini");
        String provider = env("SCNET_EXAMPLE_PROVIDER", "openai");
        String which = args.length > 0 ? args[0] : "both";

        if ("router".equals(which) || "both".equals(which)) {
            runRouter(provider, key, baseUrl, model);
        }
        if ("chain".equals(which) || "both".equals(which)) {
            runChain(provider, key, baseUrl, model);
        }
        if ("chain-stream".equals(which)) {
            runChainStream(provider, key, baseUrl, model);
        }
        if ("system".equals(which)) {
            runSystem(provider, key, baseUrl, model);
        }
    }

    private static void runRouter(String provider, String key, String baseUrl, String model) {
        long started = System.currentTimeMillis();
        Recorder master = new Recorder(client(provider, key, baseUrl, model));
        Recorder qa = new Recorder(client(provider, key, baseUrl, model));
        Recorder dev = new Recorder(client(provider, key, baseUrl, model));
        try (Agent agent = Agent.create("agentscope")) {
            agent.definition(AgentDefinition.builder()
                    .id("leader").name("总控").description("只负责选择执行者")
                    .leader(true).instruction("你是路由者，根据问题选择子 Agent，不要自己回答。")
                    .build());
            agent.chatClient(master);
            agent.mode(AgentMode.ROUTER);
            agent.subAgent(AgentDefinition.builder()
                    .id("qa-agent").name("问答助手").description("回答常识与算术问题")
                    .instruction("你是问答助手，只输出最终答案。")
                    .chatClient(qa).build());
            agent.subAgent(AgentDefinition.builder()
                    .id("dev-agent").name("开发助手").description("编写代码")
                    .instruction("你是开发工程师，只输出代码。")
                    .chatClient(dev).build());

            String question = "请让 qa-agent 回答：1+1 等于几？只输出一个数字。";
            List<AgentStreamEvent> events = agent.runStream(question)
                    .collectList()
                    .block(Duration.ofSeconds(120));
            String traceSelected = AgentRoutingTrace.selectedAgent(events);
            String output = events == null ? "" : events.stream()
                    .filter(event -> event.getType() == AgentStreamEvent.Type.COMPLETE)
                    .map(AgentStreamEvent::getToolOutput)
                    .filter(Objects::nonNull)
                    .reduce((first, second) -> second)
                    .orElse("");
            System.out.println("==== RESULT router traceSelectedAgent=" + traceSelected);
            System.out.println("==== RESULT router qaCalls=" + qa.prompts.size()
                    + " qaAskedArithmetic=" + qa.contains("1+1"));
            System.out.println("==== RESULT router devCalls=" + dev.prompts.size());
            System.out.println("==== RESULT router output=" + oneLine(output));
            System.out.println("==== RESULT router elapsedMs=" + (System.currentTimeMillis() - started));
        } catch (RuntimeException failure) {
            System.out.println("==== RESULT router error=" + failure.getClass().getSimpleName()
                    + ": " + oneLine(failure.getMessage()));
        }
    }

    private static void runChainStream(String provider, String key, String baseUrl, String model) {
        long started = System.currentTimeMillis();
        Recorder a = new Recorder(client(provider, key, baseUrl, model));
        Recorder b = new Recorder(client(provider, key, baseUrl, model));
        try (RouterAgent router = RouterAgent.create()
                .agent(definition("a", "A", "系统A：只输出 A1", a))
                .agent(definition("b", "B", "系统B：回显输入并追加 B2", b))) {
            List<AgentStreamEvent> events = router.runStream("开始")
                    .collectList()
                    .block(Duration.ofSeconds(120));
            String output = events == null ? "" : events.stream()
                    .filter(event -> event.getType() == AgentStreamEvent.Type.REASONING_DELTA)
                    .map(AgentStreamEvent::getDelta)
                    .filter(Objects::nonNull)
                    .reduce("", String::concat);
            String aPrompt = a.prompts.isEmpty() ? null : a.prompts.get(0);
            String aReply = a.replies.isEmpty() ? null : a.replies.get(0);
            String bPrompt = b.prompts.isEmpty() ? null : b.prompts.get(0);
            System.out.println("==== RESULT chain-stream aPrompt=" + oneLine(aPrompt));
            System.out.println("==== RESULT chain-stream aSystem="
                    + oneLine(a.systems.isEmpty() ? null : a.systems.get(0)));
            System.out.println("==== RESULT chain-stream bPromptEqualsAReply=" + equalsText(aReply, bPrompt));
            System.out.println("==== RESULT chain-stream bSystem="
                    + oneLine(b.systems.isEmpty() ? null : b.systems.get(0)));
            System.out.println("==== RESULT chain-stream output=" + oneLine(output));
            System.out.println("==== RESULT chain-stream containsA1=" + output.contains("A1"));
            System.out.println("==== RESULT chain-stream containsB2=" + output.contains("B2"));
            System.out.println("==== RESULT chain-stream elapsedMs=" + (System.currentTimeMillis() - started));
        } catch (RuntimeException failure) {
            System.out.println("==== RESULT chain-stream error=" + failure.getClass().getSimpleName()
                    + ": " + oneLine(failure.getMessage()));
        }
    }

    private static void runChain(String provider, String key, String baseUrl, String model) {
        long started = System.currentTimeMillis();
        Recorder a = new Recorder(client(provider, key, baseUrl, model));
        Recorder b = new Recorder(client(provider, key, baseUrl, model));
        try (RouterAgent router = RouterAgent.create()
                .agent(definition("a", "A", "只输出 A1", a))
                .agent(definition("b", "B", "回显输入并追加 B2", b))) {
            AgentResponse response = router.run("开始");
            String aPrompt = a.prompts.isEmpty() ? null : a.prompts.get(0);
            String aReply = a.replies.isEmpty() ? null : a.replies.get(0);
            String bPrompt = b.prompts.isEmpty() ? null : b.prompts.get(0);
            String bReply = b.replies.isEmpty() ? null : b.replies.get(0);
            System.out.println("==== RESULT chain aPrompt=" + oneLine(aPrompt));
            System.out.println("==== RESULT chain bPromptEqualsAReply=" + equalsText(aReply, bPrompt));
            System.out.println("==== RESULT chain aReply=" + oneLine(aReply));
            System.out.println("==== RESULT chain bReply=" + oneLine(bReply));
            System.out.println("==== RESULT chain output=" + oneLine(response.getOutput()));
            String out = response.getOutput() == null ? "" : response.getOutput();
            System.out.println("==== RESULT chain containsA1=" + out.contains("A1"));
            System.out.println("==== RESULT chain containsB2=" + out.contains("B2"));
            System.out.println("==== RESULT chain elapsedMs=" + (System.currentTimeMillis() - started));
        } catch (RuntimeException failure) {
            System.out.println("==== RESULT chain error=" + failure.getClass().getSimpleName()
                    + ": " + oneLine(failure.getMessage()));
        }
    }

    private static void runSystem(String provider, String key, String baseUrl, String model) {
        ChatClient client = client(provider, key, baseUrl, model);
        System.out.println("==== RESULT system clientClass=" + client.getClass().getName());
        client.system("你是严格指令执行器：只输出 A1，不要输出任何其它文字。");
        String reply = client.chatSync("开始");
        System.out.println("==== RESULT system reply=" + oneLine(reply));
    }

    private static AgentDefinition definition(String id, String name, String instruction, ChatClient client) {
        return AgentDefinition.builder()
                .id(id).name(name).description(instruction).instruction(instruction)
                .chatClient(client).build();
    }

    private static ChatClient client(String provider, String key, String baseUrl, String model) {
        return ChatClient.create(provider, key, baseUrl).model(model);
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    private static boolean equalsText(String left, String right) {
        return left != null && left.equals(right);
    }

    private static String oneLine(String text) {
        if (text == null) {
            return "null";
        }
        String flat = text.replace("\r", " ").replace("\n", " ").trim();
        return flat.length() > 200 ? flat.substring(0, 200) + "..." : flat;
    }

    /** 记录真实客户端收到的 prompt 与返回文本，其余方法走默认实现。 */
    private static final class Recorder implements ChatClient {
        private final ChatClient delegate;
        private final List<String> prompts = new ArrayList<>();
        private final List<String> replies = new ArrayList<>();
        private final List<String> systems = new ArrayList<>();

        private Recorder(ChatClient delegate) {
            this.delegate = delegate;
        }

        @Override
        public ChatClientSetting getSetting() {
            return delegate.getSetting();
        }

        @Override
        public String getModel() {
            return delegate.getModel();
        }

        @Override
        public String getApiKey() {
            return delegate.getApiKey();
        }

        @Override
        public String getBaseUrl() {
            return delegate.getBaseUrl();
        }

        @Override
        public ChatClient system(String system) {
            systems.add(system);
            delegate.system(system);
            return this;
        }

        @Override
        public String chatSync(String prompt) {
            prompts.add(prompt);
            String reply = delegate.chatSync(prompt);
            replies.add(reply);
            return reply;
        }

        private boolean contains(String token) {
            for (String prompt : prompts) {
                if (prompt != null && prompt.contains(token)) {
                    return true;
                }
            }
            return false;
        }
    }
}
