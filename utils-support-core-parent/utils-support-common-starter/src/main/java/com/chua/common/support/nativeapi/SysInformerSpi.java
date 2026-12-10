package com.chua.common.support.nativeapi;

/**
 * sysinformer 深度采集能力的 native SPI。
 *
 * <p>由 {@code utils-support-native-sysinformer} 模块提供实现（SPI 名 {@code sysinformer}），
 * 通过 {@code sysinformer.dll} 暴露进程 / 句柄 / 模块 / 内存条 / 磁盘 IO / 电池 / 传感器 / GPU
 * 等结构化查询。实现缺失或原生产物加载失败时 {@link NativeServices#get(Class)} 返回
 * {@code null}，调用方据此回退到 OSHI 或 PowerShell，不得让采集链路整体失败。</p>
 *
 * <p>操作名与参数均由实现自行解释，这里只约定「一个操作名 + 一段 JSON 入参 → 一段 JSON 出参」，
 * 以避免每新增一个查询就在契约上加一个方法。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public interface SysInformerSpi extends NativeService {

    /**
     * 执行一次 sysinformer 查询。
     *
     * @param op      操作名，如 {@code process.list} / {@code memory.modules} / {@code disk.io}
     * @param argsJson JSON 形式入参；无参时传 {@code "{}"}，不得为 {@code null}
     * @return 结果 JSON；查询失败返回 {@code null}
     */
    String call(String op, String argsJson);

    /**
     * 原生产物报告的当前平台标识。
     *
     * @return 平台标识（如 {@code windows-x86_64}）；不可用时返回空串
     */
    default String platform() {
        return "";
    }
}
