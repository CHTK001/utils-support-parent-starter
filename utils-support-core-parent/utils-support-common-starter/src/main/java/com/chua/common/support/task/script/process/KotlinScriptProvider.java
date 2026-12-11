package com.chua.common.support.task.script.process;

import com.chua.common.support.spi.annotations.Spi;

import java.nio.file.Path;

/**
 * Kotlin 脚本引擎：调用本机 kotlinc 以 {@code -script} 方式执行 {@code .kts}。
 *
 * <p>SPI 注册名 {@code kotlin}（别名 {@code kts}）。Kotlin 官方只提供完整的
 * {@code kotlinc} 编译器，没有像 Groovy/JDK 那样可嵌入的轻量脚本入口，因此与
 * shell/node/php 同口径：解释器由部署机提供，缺失时 {@link #loadScript(Path)} 跳过校验、
 * 执行时抛出可读的「未找到解释器」。</p>
 *
 * <p>保存期不做语法检查：{@code kotlinc -script} 会直接执行脚本，用它做校验会产生副作用；
 * 纯编译校验需要完整编译参数与依赖，代价高于收益。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
@Spi({"kotlin", "kts"})
public class KotlinScriptProvider extends ProcessScriptProvider {

    /**
     * 引擎名
     */
    private static final String ENGINE_NAME = "kotlin";

    /**
     * 获取引擎名称。
     *
     * @return 引擎名 {@code kotlin}
     */
    @Override
    public String engineName() {
        return ENGINE_NAME;
    }

    /**
     * 解释器候选：Windows 上是 {@code kotlinc.bat}，其它平台是 {@code kotlinc}。
     *
     * @return 候选命令
     */
    @Override
    protected String[] interpreterCandidates() {
        return new String[]{"kotlinc.bat", "kotlinc", "kotlinc.cmd"};
    }

    /**
     * 解释器探测参数：{@code kotlinc -version}。
     *
     * @return 探测参数
     */
    @Override
    protected String[] probeArgs() {
        return new String[]{"-version"};
    }

    /**
     * 执行前置参数：{@code kotlinc -script <文件> [参数]}。
     *
     * @return 前置参数
     */
    @Override
    protected String[] preArgs() {
        return new String[]{"-script"};
    }

    /**
     * 不做保存期语法检查（{@code -script} 会直接执行）。
     *
     * @param scriptPath 脚本路径
     * @return 恒为 {@code null}
     */
    @Override
    protected String[] checkArgs(Path scriptPath) {
        return null;
    }
}
