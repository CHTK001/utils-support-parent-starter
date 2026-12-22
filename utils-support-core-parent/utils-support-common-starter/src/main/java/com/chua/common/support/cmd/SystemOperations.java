package com.chua.common.support.cmd;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 系统操作门户：跨实现的命令执行与查询。
 *
 * <p>本接口不引用任何 JavaCPP / ProcessBuilder 类型，SPI 实现由
 * {@code utils-support-javacv-starter} 的 {@code javacpp} 承载：命令经
 * {@code org.bytedeco.javacpp.tools.CommandExecutor} 执行，退出码与输出流由 JavaCPP
 * 工具链保证跨平台。</p>
 *
 * <p>SPI 索引文件：{@code META-INF/extensions/com.chua.common.support.cmd.SystemOperations}</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface SystemOperations {

    /**
     * 执行命令并等待结束
     *
     * @param command 命令 argv（首项是程序名，后续是参数）
     * @return 执行结果
     */
    default Result run(List<String> command) {
        return run(command, null, null);
    }

    /**
     * 执行命令并等待结束（指定工作目录与环境变量）
     *
     * @param command  命令 argv
     * @param cwd      工作目录，null 表示继承当前进程
     * @param env      追加/覆盖的环境变量，null 表示继承当前进程环境
     * @return 执行结果
     */
    Result run(List<String> command, Path cwd, Map<String, String> env);

    /**
     * 执行命令并等待结束（带超时）
     *
     * @param command 命令 argv
     * @param cwd     工作目录
     * @param env     环境变量
     * @param timeout 超时；null 表示无超时
     * @return 执行结果
     */
    default Result run(List<String> command, Path cwd, Map<String, String> env, Duration timeout) {
        return run(command, cwd, env);
    }

    /**
     * 便捷：执行单条命令字符串（按 shell 默认方式切分）
     *
     * @param command 命令行
     * @return 执行结果
     */
    default Result run(String command) {
        return run(split(command), null, null);
    }

    /**
     * 实现名
     *
     * @return 实现名
     */
    String name();

    /**
     * 按空格切分命令行（保留引号包裹）
     *
     * @param command 命令行
     * @return argv
     */
    static List<String> split(String command) {
        List<String> argv = new ArrayList<>(8);
        if (command == null || command.isBlank()) {
            return argv;
        }
        boolean inSingle = false;
        boolean inDouble = false;
        boolean hasToken = false;
        StringBuilder token = new StringBuilder(32);
        int length = command.length();
        for (int i = 0; i < length; i++) {
            char c = command.charAt(i);
            if (c == '\'' && !inDouble) {
                inSingle = !inSingle;
                hasToken = true;
                continue;
            }
            if (c == '"' && !inSingle) {
                inDouble = !inDouble;
                hasToken = true;
                continue;
            }
            boolean blank = (c == ' ' || c == '\t') && !inSingle && !inDouble;
            if (blank) {
                if (hasToken || token.length() > 0) {
                    argv.add(token.toString());
                    token.setLength(0);
                    hasToken = false;
                }
                continue;
            }
            token.append(c);
            hasToken = true;
        }
        if (hasToken || token.length() > 0) {
            argv.add(token.toString());
        }
        return argv;
    }

    /**
     * 执行结果
     *
     * @param exitCode 退出码（0=成功）
     * @param stdout   标准输出（UTF-8 文本）
     * @param stderr   标准错误（UTF-8 文本）
     * @param elapsed  耗时
     */
    record Result(int exitCode, String stdout, String stderr, Duration elapsed) {
        /**
         * 是否成功（退出码 0 且未超时）
         *
         * @return 是则 true
         */
        public boolean success() {
            return exitCode == 0;
        }
    }
}
