package com.chua.common.support.task.clean;

/**
 * 清理提供方 SPI：每个可清理的存储/域各实现一个，按名登记
 * {@code META-INF/extensions/com.chua.common.support.task.clean.CleanProvider}。
 *
 * <p><b>本门户不假定「过期」</b>：清理边界由 {@link CleanPolicy} 表达（保留天数、
 * 最大条数、最大字节数，与备份保留策略同口径），实现按自己的存储语义判定可清理范围。
 * 有状态实现（如需要数据源的存储引擎）由宿主显式注册到 {@link CleanFlow}，
 * 不依赖 SPI 无参实例化——SPI 实例化失败只跳过该提供方，不影响其它提供方。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
public interface CleanProvider {

    /**
     * 提供方名称（与 SPI 名一致的短名，如 {@code travel}）。
     *
     * @return 名称
     */
    String name();

    /**
     * 当前是否可执行清理（资源已装配且未关闭）。
     *
     * @return 可用返回 true
     */
    default boolean available() {
        return true;
    }

    /**
     * 按策略预览可清理条数（只读，不删除）。
     *
     * @param policy 清理策略
     * @return 可清理条数；无法统计返回 0
     */
    long cleanable(CleanPolicy policy);

    /**
     * 按策略执行清理。
     *
     * @param policy 清理策略
     * @param limit  单次最多清理条数（非正表示不限）
     * @return 清理结果（非 null；失败也要返回带原因的结果，不抛异常打断整批）
     */
    CleanReport clean(CleanPolicy policy, int limit);
}
