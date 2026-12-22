package com.chua.common.support.math;

/**
 * Numpy 门户：跨实现的数值数组容器。
 *
 * <p>本接口只暴露形状/类型/数据访问与常用运算，不引用 JavaCPP / numpy 类型。
 * 实现由 SPI 提供，典型落点：
 * <ul>
 *   <li>JavaCPP 实现（{@code utils-support-javacv-starter}）：用 {@code org.bytedeco.javacpp.DoublePointer}
 *       承载，宿主能走 native 加速就走，否则退回纯 Java 循环</li>
 *   <li>未来若接入 numpy 原生预设，可由 {@code utils-support-javacv-numpy-starter} 提供</li>
 * </ul>
 * </p>
 *
 * <p>生命周期：实现是 {@link AutoCloseable}，遵循 try-with-resources；{@link #close()}
 * 幂等。实现持有 native 缓冲时必须释放。</p>
 *
 * <p>数据布局：按 C 顺序（行优先），元素尺寸与 {@link MatType} 对齐；{@code data()}
 * 返回副本，写入走 {@code put*} 系列方法。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface Numpy extends AutoCloseable {

    /**
     * 维度数（1~4）
     *
     * @return 维度数
     */
    int ndim();

    /**
     * 指定维度长度
     *
     * @param axis 维度下标（0 开始）
     * @return 该维度长度
     */
    int shape(int axis);

    /**
     * 全部维度长度（副本）
     *
     * @return 维度数组
     */
    int[] shape();

    /**
     * 总元素数
     *
     * @return 总元素数
     */
    default long size() {
        long n = 1;
        int[] s = shape();
        for (int v : s) {
            n *= v;
        }
        return n;
    }

    /**
     * 元素类型
     *
     * @return 元素类型
     */
    com.chua.common.support.image.MatType dtype();

    /**
     * 读出为 double 数组（副本）
     *
     * @return double 数组
     */
    double[] toDoubleArray();

    /**
     * 读出为 float 数组（副本）
     *
     * @return float 数组
     */
    float[] toFloatArray();

    /**
     * 读出为 int 数组（副本）
     *
     * @return int 数组
     */
    int[] toIntArray();

    /**
     * 读出为 byte 数组（副本）
     *
     * @return byte 数组
     */
    byte[] data();

    /**
     * 整段覆写
     *
     * @param values double 数组（长度必须等于 {@link #size()}）
     * @throws IllegalArgumentException 长度不匹配时抛出
     */
    void put(double[] values);

    /**
     * 克隆（内容一致）
     *
     * @return 新 Numpy，必须关闭
     */
    Numpy clone();

    /**
     * 是否已关闭
     *
     * @return 已关闭返回 true
     */
    boolean closed();

    @Override
    void close();
}
