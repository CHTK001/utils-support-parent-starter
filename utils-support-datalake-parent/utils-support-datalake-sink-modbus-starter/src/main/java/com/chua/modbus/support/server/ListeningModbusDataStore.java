package com.chua.modbus.support.server;

import java.util.function.Consumer;

/**
 * 带写入事件的 Modbus 数据区装饰器（被动采集用）。
 *
 * <p>Modbus 从站本身不提供「被写入」回调：设备/上位机写寄存器或线圈后，
 * 服务端只更新数据区。被动采集需要把这类写入变成事件，因此这里包一层
 * {@link ModbusDataStore}：读路径直通，写路径在**委托写成功之后**通知监听器
 * （越界等失败写入不会触发，避免把被拒绝的写当成设备上报）。</p>
 *
 * <p>监听器在调用方（服务端连接线程）同步执行，实现方应只做「投递/入队」，
 * 不要在里面做长耗时 IO；抛出的异常只记入本装饰器计数，不影响写请求结果。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class ListeningModbusDataStore implements ModbusDataStore {

    /**
     * 数据区名称：保持寄存器
     */
    public static final String AREA_HOLDING = "holding";

    /**
     * 数据区名称：输入寄存器
     */
    public static final String AREA_INPUT = "input";

    /**
     * 数据区名称：线圈
     */
    public static final String AREA_COIL = "coil";

    /**
     * 数据区名称：离散输入
     */
    public static final String AREA_DISCRETE = "discrete";

    private final ModbusDataStore delegate;

    private final Consumer<WriteEvent> listener;

    /**
     * 一次写入事件。
     *
     * @param area      数据区（holding/input/coil/discrete）
     * @param address   起始地址（0 基址）
     * @param values    写入值：寄存器为 {@code int[]}，位区为 {@code boolean[]}
     * @param timestamp 事件时刻（毫秒）
     */
    public record WriteEvent(String area, int address, Object values, long timestamp) {

        /**
         * 写入数量。
         *
         * @return 数量
         */
        public int size() {
            if (values instanceof int[] registers) {
                return registers.length;
            }
            if (values instanceof boolean[] bits) {
                return bits.length;
            }
            return 0;
        }
    }

    /**
     * 构造装饰器。
     *
     * @param delegate 实际数据区，不能为空
     * @param listener 写入监听器，可为 null（等价于不装饰）
     */
    public ListeningModbusDataStore(ModbusDataStore delegate, Consumer<WriteEvent> listener) {
        if (delegate == null) {
            throw new IllegalArgumentException("Modbus 数据区不能为空");
        }
        this.delegate = delegate;
        this.listener = listener;
    }

    @Override
    public int[] readHoldingRegisters(int address, int quantity) {
        return delegate.readHoldingRegisters(address, quantity);
    }

    @Override
    public void writeHoldingRegisters(int address, int[] values) {
        delegate.writeHoldingRegisters(address, values);
        fire(AREA_HOLDING, address, values);
    }

    @Override
    public int[] readInputRegisters(int address, int quantity) {
        return delegate.readInputRegisters(address, quantity);
    }

    @Override
    public void writeInputRegisters(int address, int[] values) {
        delegate.writeInputRegisters(address, values);
        fire(AREA_INPUT, address, values);
    }

    @Override
    public boolean[] readCoils(int address, int quantity) {
        return delegate.readCoils(address, quantity);
    }

    @Override
    public void writeCoils(int address, boolean[] values) {
        delegate.writeCoils(address, values);
        fire(AREA_COIL, address, values);
    }

    @Override
    public boolean[] readDiscreteInputs(int address, int quantity) {
        return delegate.readDiscreteInputs(address, quantity);
    }

    @Override
    public void writeDiscreteInputs(int address, boolean[] values) {
        delegate.writeDiscreteInputs(address, values);
        fire(AREA_DISCRETE, address, values);
    }

    @Override
    public int getSize() {
        return delegate.getSize();
    }

    /**
     * 通知监听器；监听器异常不外抛（写请求已经成功，不能因采集侧故障回异常给设备）。
     *
     * @param area    数据区
     * @param address 起始地址
     * @param values  写入值
     */
    private void fire(String area, int address, Object values) {
        Consumer<WriteEvent> current = listener;
        if (current == null) {
            return;
        }
        try {
            current.accept(new WriteEvent(area, address, values, System.currentTimeMillis()));
        } catch (RuntimeException ignored) {
            // 采集侧投递失败不影响从站写入结果；失败由采集器状态计数体现
        }
    }
}
