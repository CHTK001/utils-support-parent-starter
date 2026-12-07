package com.chua.common.support.ai.agent;

import com.chua.common.support.lang.cmd.CmdExecutors;
import com.chua.common.support.lang.cmd.CmdResult;
import com.chua.common.support.utils.StringUtils;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 受限的 shell 执行工具。
 *
 * <p>给「宿主进程内、本来没有 shell」的 Agent 实现提供一个可开关的命令执行能力，
 * 用于补齐 {@code shell-control} 能力位。设计上按最严格策略：</p>
 *
 * <ol>
 *   <li><b>默认不装配</b>：调用方必须显式传 {@code enabled=true} 才会拿到工具，
 *       未显式开启时不返回任何工具，{@code supportedFeatures()} 也不应声明该位；</li>
 *   <li><b>限定工作目录</b>：命令只能在给定目录内执行，且不继承宿主环境变量
 *       （{@code withEnvironmentInheritance(false)}），避免带上凭据；</li>
 *   <li><b>固定超时</b>：超时即终止并返回错误，不让命令长期占用线程；</li>
 *   <li><b>输出截断</b>：头尾受限，防止一次命令把内存打满；</li>
 *   <li><b>高危拒绝</b>：先经 {@link ToolRiskPolicy#classify} 分级，
 *       被判为危险级的命令直接拒绝执行并返回原因，要求走人工确认流程。</li>
 * </ol>
 *
 * <p><b>不提供的能力</b>：交互式命令（无 stdin 注入）、后台常驻进程、跨目录执行。
 * 这些需要会话或进程树管理，与「一次调用一个结果」的工具模型不兼容。</p>
 *
 * @author CH
 */
public final class AgentShellTool {

    /** 工具名。 */
    public static final String NAME = "shell";

    /** 默认超时（毫秒）。 */
    private static final long DEFAULT_TIMEOUT_MILLIS = 30_000L;

    /** 输出保留的最大字符数（头 + 尾各一半）。 */
    private static final int MAX_OUTPUT_CHARS = 16_000;

    /** 禁止实例化。 */
    private AgentShellTool() {
    }

    /**
     * 构建 shell 工具；调用方负责只在显式开启时调用本方法。
     *
     * @param workspace     允许执行的工作目录，不能为空且必须存在
     * @param timeoutMillis 单次命令超时（毫秒），非正数取默认值
     * @return 可注册进 Agent 的工具
     * @throws IllegalArgumentException 工作目录为空或不存在
     */
    public static AgentTool create(String workspace, long timeoutMillis) {
        if (StringUtils.isBlank(workspace)) {
            throw new IllegalArgumentException("shell 工具需要显式工作目录");
        }
        Path root = Path.of(workspace).toAbsolutePath().normalize();
        if (!Files.isDirectory(root)) {
            throw new IllegalArgumentException("shell 工作目录不存在: " + root);
        }
        long timeout = timeoutMillis > 0 ? timeoutMillis : DEFAULT_TIMEOUT_MILLIS;
        File directory = root.toFile();

        return AgentTool.builder()
                .name(NAME)
                .description("在当前工作目录内执行一条命令并返回输出。"
                        + "仅支持一次调用返回一个结果，不支持交互式或常驻进程。"
                        + "危险命令会被拒绝，需人工确认后由用户自行执行。")
                .parameters(Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "command", Map.of("type", "string",
                                        "description", "要执行的完整命令行"),
                                "timeoutSeconds", Map.of("type", "integer",
                                        "description", "可选超时秒数（不超过服务端上限）")),
                        "required", List.of("command"),
                        "additionalProperties", false))
                .executor(arguments -> execute(root, directory, timeout, arguments))
                .build();
    }

    /**
     * 执行一次命令。
     *
     * @param root      规范化后的工作目录
     * @param directory 交给执行器的工作目录
     * @param timeout   服务端上限（毫秒）
     * @param arguments 工具入参
     * @return 供模型阅读的结果文本
     */
    private static String execute(Path root, File directory, long timeout, Map<String, Object> arguments) {
        Object rawCommand = arguments == null ? null : arguments.get("command");
        String command = rawCommand instanceof String text ? text.trim() : "";
        if (command.isEmpty()) {
            return "ERROR: 缺少 command 参数";
        }

        // 1) 高危分级：危险级直接拒绝，不进入执行器
        String risk = ToolRiskPolicy.classify(AgentShellTool.NAME, command);
        if (ToolRiskPolicy.isDangerous(risk)) {
            return "DENIED: 该命令被判定为危险级（" + risk + "），已拒绝执行。"
                    + "如确需执行，请由用户在受控终端中手动运行。";
        }

        // 2) 命令必须在工作目录内：拒绝显式切换到目录外的写法
        String escaped = escapeCheck(root, command);
        if (escaped != null) {
            return escaped;
        }

        long effective = timeout;
        Object rawTimeout = arguments.get("timeoutSeconds");
        if (rawTimeout instanceof Number number && number.longValue() > 0) {
            effective = Math.min(timeout, number.longValue() * 1000L);
        }

        // 3) 执行：不继承宿主环境变量，避免把凭据带进子进程
        String[] argv = CmdExecutors.parseCommand(command);
        CmdResult result;
        try {
            result = CmdExecutors.execute(argv, effective, TimeUnit.MILLISECONDS,
                    directory, Map.of(), null);
        } catch (RuntimeException e) {
            return "ERROR: 命令执行失败: " + e.getMessage();
        }
        return render(result);
    }

    /**
     * 拒绝显式离开工作目录的命令。
     *
     * <p>只做粗粒度检查：拦截 {@code cd ..}、绝对路径切换等明显越界写法。
     * 这不是安全沙箱——shell 本就能用任意方式访问文件系统，真正的边界靠
     * 「默认不装配 + 工作目录 + 不继承环境」三道闸门，以及上游的审批链。</p>
     *
     * @param root    工作目录
     * @param command 原始命令
     * @return 拒绝原因；通过检查返回 null
     */
    private static String escapeCheck(Path root, String command) {
        String lowered = command.toLowerCase(java.util.Locale.ROOT);
        if (lowered.contains("cd ..") || lowered.contains("cd /") || lowered.contains("cd \\")) {
            return "DENIED: shell 工具不允许切换工作目录（" + root + "）。";
        }
        return null;
    }

    /**
     * 渲染执行结果。
     *
     * @param result 执行结果
     * @return 供模型阅读的文本
     */
    private static String render(CmdResult result) {
        StringBuilder sb = new StringBuilder(256);
        if (result == null) {
            return "ERROR: 执行器未返回结果";
        }
        if (result.isTimeout()) {
            sb.append("ERROR: 命令超时\n");
        }
        sb.append("exitCode: ").append(result.getExitCode()).append('\n');
        String stdout = result.getStdout();
        String stderr = result.getStderr();
        if (StringUtils.isNotBlank(stdout)) {
            sb.append("--- stdout ---\n").append(truncate(stdout)).append('\n');
        }
        if (StringUtils.isNotBlank(stderr)) {
            sb.append("--- stderr ---\n").append(truncate(stderr)).append('\n');
        }
        if (StringUtils.isBlank(stdout) && StringUtils.isBlank(stderr)) {
            sb.append("(无输出)\n");
        }
        return sb.toString();
    }

    /**
     * 头尾截断，避免超长输出撑爆上下文。
     *
     * @param text 原始文本
     * @return 截断后的文本
     */
    private static String truncate(String text) {
        if (text.length() <= MAX_OUTPUT_CHARS) {
            return text;
        }
        int half = MAX_OUTPUT_CHARS / 2;
        String head = text.substring(0, half);
        String tail = text.substring(text.length() - half);
        return head + "\n...(" + (text.length() - MAX_OUTPUT_CHARS) + " 字符已省略)...\n" + tail;
    }

    /**
     * 拆出命令首词，便于判断是否属于被禁的解释器（保留给后续扩展）。
     *
     * @param command 完整命令
     * @return 首个词；为空时返回空串
     */
    static String firstToken(String command) {
        if (command == null) {
            return "";
        }
        String trimmed = command.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        List<String> parts = new ArrayList<>(List.of(trimmed.split("\\s+")));
        return parts.isEmpty() ? "" : parts.get(0);
    }
}