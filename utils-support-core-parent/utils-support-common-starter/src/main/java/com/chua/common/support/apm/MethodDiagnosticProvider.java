package com.chua.common.support.apm;

/**
 * 受限方法诊断 SPI。实现由宿主容器按需提供，上层不依赖诊断工具或服务器持久层。
 * 实现必须自行校验当前管理员身份、目标归属与执行上限，不能信任调用方传入的身份。
 */
public interface MethodDiagnosticProvider {

    /** 实现名称，用于明确选择；不预设默认工具。 */
    String name();

    /** 执行一次受限诊断，不接受原始终端命令或表达式。 */
    Result diagnose(Request request);

    /** 目标由管理员明确指定，不根据应用名/日志实例名猜测项目或进程。 */
    record Request(long projectId, String className, String methodName,
                   int maxSamples, int timeoutSeconds, int telnetPort) {
    }

    /** success 只表示命令正常结束，不保证采集到了调用；原始输出由管理员检查。 */
    record Result(boolean success, String message, String output) {
    }
}
