package com.chua.deeplearning.support.agent.cli;

import com.chua.common.support.lang.json.JsonNode;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 探针专用假 CLI 适配器：把任意解释器当作原生运行时，argv 直接带脚本路径。
 *
 * <p>用于在无真实 CLI 二进制的机器上验证 {@link AbstractCliAgent} 的真实执行路径
 * （真子进程、真 stdout 解析、真退出码）。仅测试用，不进生产代码。</p>
 *
 * @author CH
 */
public final class FakeCliAgent extends AbstractCliAgent {

    /** 解释器路径（如 python.exe / node.exe）。 */
    private final Path interpreter;

    /** 脚本路径。 */
    private final Path script;

    /**
     * 构造。
     *
     * @param interpreter 解释器
     * @param script      脚本
     */
    public FakeCliAgent(Path interpreter, Path script) {
        super("fake-cli", "fake-cli");
        this.interpreter = interpreter;
        this.script = script;
    }

    @Override
    protected List<String> command(Path executable, Channel channel, String nativeSession, Path stateDirectory) {
        List<String> argv = new ArrayList<>();
        argv.add(interpreter.toString());
        argv.add(script.toString());
        return argv;
    }

    @Override
    protected Map<String, String> environment(Channel channel, Path stateDirectory) throws IOException {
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
