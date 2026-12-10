package com.chua.deeplearning.support.agent.cli;

import com.chua.common.support.lang.json.JsonNode;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 探针夹具：在 {@link AbstractCliAgent} 的真实执行路径上记录每轮
 * {@code command(...)} 收到的 {@code nativeSession}。
 *
 * <p>会话延续的判据必须是「第二轮子进程 argv 里真的带上了第一轮的会话 UUID」，
 * 而不是反射私有字段——后者只证明命名空间算对了，不证明执行链路真的续上了。</p>
 *
 * <p>仅测试用，不进生产代码。</p>
 *
 * @author CH
 */
public final class RecordingCliAgent extends AbstractCliAgent {

    /** 每轮 command 收到的 nativeSession，按时间顺序记录（允许 null）。 */
    private static final List<String> SESSIONS = new ArrayList<>();

    /** 解释器路径（如 python.exe）。 */
    private final Path interpreter;

    /** 脚本路径。 */
    private final Path script;

    /**
     * 构造。
     *
     * @param interpreter 解释器
     * @param script      脚本
     */
    public RecordingCliAgent(Path interpreter, Path script) {
        super("session-probe", "session-probe");
        this.interpreter = interpreter;
        this.script = script;
    }

    /**
     * 清空历史记录。
     */
    public static void reset() {
        SESSIONS.clear();
    }

    /**
     * 已记录的 nativeSession 快照。
     *
     * @return 可变副本（元素允许为 null）
     */
    public static List<String> recordedSessions() {
        return new ArrayList<>(SESSIONS);
    }

    @Override
    protected List<String> command(Path executable, Channel channel, String nativeSession, Path stateDirectory) {
        SESSIONS.add(nativeSession);
        List<String> argv = new ArrayList<>();
        argv.add(interpreter.toString());
        argv.add(script.toString());
        return argv;
    }

    @Override
    protected Map<String, String> environment(Channel channel, Path stateDirectory) {
        return Map.of("PYTHONIOENCODING", "utf-8", "PYTHONUTF8", "1");
    }

    @Override
    protected Path npmExecutable(Path npmDirectory) {
        // 本适配器不经 npm 安装，没有可回退的原生布局。
        return null;
    }

    @Override
    protected void parse(CliAgentProtocol protocol, JsonNode event) {
        // 假脚本输出 Claude Code 的 stream-json 形状，交给真实解析器。
        protocol.claude(event);
    }
}
