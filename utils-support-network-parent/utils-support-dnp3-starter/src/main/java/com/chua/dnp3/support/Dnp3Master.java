package com.chua.dnp3.support;

import io.stepfunc.dnp3.AnalogInput;
import io.stepfunc.dnp3.AssociationConfig;
import io.stepfunc.dnp3.AssociationHandler;
import io.stepfunc.dnp3.AssociationId;
import io.stepfunc.dnp3.AssociationInformation;
import io.stepfunc.dnp3.BinaryInput;
import io.stepfunc.dnp3.Classes;
import io.stepfunc.dnp3.ClientState;
import io.stepfunc.dnp3.ConnectStrategy;
import io.stepfunc.dnp3.Counter;
import io.stepfunc.dnp3.EndpointList;
import io.stepfunc.dnp3.EventClasses;
import io.stepfunc.dnp3.Flags;
import io.stepfunc.dnp3.FrozenCounter;
import io.stepfunc.dnp3.FunctionCode;
import io.stepfunc.dnp3.HeaderInfo;
import io.stepfunc.dnp3.LinkErrorMode;
import io.stepfunc.dnp3.MasterChannel;
import io.stepfunc.dnp3.MasterChannelConfig;
import io.stepfunc.dnp3.ReadHandler;
import io.stepfunc.dnp3.Request;
import io.stepfunc.dnp3.Runtime;
import io.stepfunc.dnp3.RuntimeConfig;
import io.stepfunc.dnp3.TaskError;
import io.stepfunc.dnp3.TaskType;
import io.stepfunc.dnp3.TimeQuality;
import io.stepfunc.dnp3.Timestamp;
import io.stepfunc.dnp3.UtcTimestamp;
import org.joou.UByte;
import org.joou.ULong;
import org.joou.UShort;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * DNP3 主站：TCP 链路 + 链路层确认 + Class 0 静态数据读取。
 *
 * <p>基于 stepfunc dnp3（Rust 原生绑定），只做「主站读从站」：连接、加关联（association）、
 * 使能链路，然后按需读 Class 0。不做控制命令（Select/Operate）、时间同步、文件传输与
 * 主动上报（unsolicited）处理。</p>
 *
 * <p>读取结果统一编码为行（Map）：{@code type}（{@code binary}/{@code analog}/{@code counter}）、
 * {@code index}、{@code value}、{@code flags}，带时标时补 {@code timestamp}。</p>
 *
 * <p>通道是有状态的（持有原生线程与 TCP 连接），一个实例只对应一条链路；
 * 断线由原生层按重连策略处理，不需要调用方重建实例。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class Dnp3Master implements AutoCloseable {

    private final Dnp3Setting setting;

    private Runtime runtime;

    private MasterChannel channel;

    private AssociationId association;

    /**
     * 构造主站（不连接）。
     *
     * @param setting 连接配置
     */
    public Dnp3Master(Dnp3Setting setting) {
        if (setting == null) {
            throw new IllegalArgumentException("DNP3 配置不能为空");
        }
        setting.validate();
        this.setting = setting;
    }

    /**
     * 建立链路并等待连接就绪。
     *
     * @throws Exception 连接超时或原生库加载失败
     */
    public synchronized void connect() throws Exception {
        if (channel != null) {
            return;
        }
        Runtime createdRuntime = new Runtime(new RuntimeConfig());
        MasterChannel createdChannel = null;
        try {
            CountDownLatch connected = new CountDownLatch(1);
            MasterChannelConfig channelConfig = new MasterChannelConfig(UShort.valueOf(setting.getMasterAddress()));
            EndpointList endpoints = new EndpointList(setting.endpoint());
            ConnectStrategy strategy = new ConnectStrategy()
                    .withMinConnectDelay(Duration.ofMillis(100))
                    .withMaxConnectDelay(Duration.ofMillis(Math.max(1_000, setting.getTimeout())))
                    .withReconnectDelay(Duration.ofMillis(500));
            createdChannel = MasterChannel.createTcpChannel(createdRuntime, LinkErrorMode.DISCARD,
                    channelConfig, endpoints, strategy, state -> {
                        if (state == ClientState.CONNECTED) {
                            connected.countDown();
                        }
                    });
            AssociationConfig associationConfig = new AssociationConfig(
                    new EventClasses(false, false, false),
                    new EventClasses(false, false, false),
                    new Classes(true, false, false, false),
                    new EventClasses(false, false, false))
                    .withResponseTimeout(Duration.ofMillis(setting.getTimeout()))
                    .withMaxQueuedUserRequests(UShort.valueOf(10))
                    .withKeepAliveTimeout(Duration.ofMillis(60_000));
            AssociationHandler timeHandler = () -> UtcTimestamp.valid(ULong.valueOf(System.currentTimeMillis()));
            association = createdChannel.addAssociation(UShort.valueOf(setting.getOutstationAddress()),
                    associationConfig, new IgnoreReadHandler(), timeHandler, new IgnoreAssociationInformation());
            createdChannel.enable();
            if (!connected.await(setting.getTimeout(), TimeUnit.MILLISECONDS)) {
                throw new IOException("DNP3 连接超时: " + setting.endpoint());
            }
            this.runtime = createdRuntime;
            this.channel = createdChannel;
        } catch (Exception e) {
            if (createdChannel != null) {
                try {
                    createdChannel.shutdown();
                } catch (RuntimeException ignored) {
                    // 关闭失败无补救动作
                }
            }
            try {
                createdRuntime.shutdown();
            } catch (RuntimeException ignored) {
                // 关闭失败无补救动作
            }
            throw e;
        }
    }

    /**
     * 是否已建立通道。
     *
     * @return true 表示已连接
     */
    public boolean isConnected() {
        return channel != null;
    }

    /**
     * 读 Class 0 静态数据（二进制输入、模拟量输入、计数器）。
     *
     * @return 行列表
     * @throws Exception 未连接或读取失败
     */
    public List<Map<String, Object>> readClass0() throws Exception {
        requireConnected();
        CollectingReadHandler handler = new CollectingReadHandler();
        Request request = Request.classRequest(true, false, false, false);
        channel.readWithHandler(association, request, handler)
                .toCompletableFuture()
                .get(setting.getTimeout(), TimeUnit.MILLISECONDS);
        return handler.rows();
    }

    /**
     * 关闭链路与原生运行时。
     */
    @Override
    public synchronized void close() {
        MasterChannel current = this.channel;
        this.channel = null;
        this.association = null;
        if (current != null) {
            try {
                current.shutdown();
            } catch (RuntimeException ignored) {
                // 关闭失败无补救动作
            }
        }
        Runtime currentRuntime = this.runtime;
        this.runtime = null;
        if (currentRuntime != null) {
            try {
                currentRuntime.shutdown();
            } catch (RuntimeException ignored) {
                // 关闭失败无补救动作
            }
        }
    }

    private void requireConnected() {
        if (channel == null) {
            throw new IllegalStateException("DNP3 连接未建立");
        }
    }

    /**
     * 收集读取结果的处理器（只关心静态数据值）。
     */
    private static final class CollectingReadHandler implements ReadHandler {

        private final List<Map<String, Object>> rows = new ArrayList<>();

        private List<Map<String, Object>> rows() {
            return rows;
        }

        @Override
        public void handleBinaryInput(HeaderInfo info, List<BinaryInput> values) {
            for (BinaryInput value : values) {
                rows.add(row("binary", value.index, value.value, value.flags, value.time));
            }
        }

        @Override
        public void handleAnalogInput(HeaderInfo info, List<AnalogInput> values) {
            for (AnalogInput value : values) {
                rows.add(row("analog", value.index, value.value, value.flags, value.time));
            }
        }

        @Override
        public void handleCounter(HeaderInfo info, List<Counter> values) {
            for (Counter value : values) {
                rows.add(row("counter", value.index,
                        value.value == null ? null : value.value.longValue(), value.flags, value.time));
            }
        }

        @Override
        public void handleFrozenCounter(HeaderInfo info, List<FrozenCounter> values) {
            for (FrozenCounter value : values) {
                rows.add(row("counter", value.index,
                        value.value == null ? null : value.value.longValue(), value.flags, value.time));
            }
        }

        private static Map<String, Object> row(String type, UShort index, Object value,
                                               Flags flags, Timestamp time) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("type", type);
            row.put("index", index == null ? -1 : index.intValue());
            row.put("value", value);
            row.put("flags", flags == null || flags.value == null ? null : flags.value.intValue());
            if (hasTime(time)) {
                row.put("timestamp", time.value.longValue());
            }
            return row;
        }

        private static boolean hasTime(Timestamp time) {
            return time != null && time.value != null
                    && time.quality != null && time.quality != TimeQuality.INVALID_TIME;
        }
    }

    /**
     * 关联级读取处理器：连接期由关联配置的启动扫描使用，本模块只丢弃。
     */
    private static final class IgnoreReadHandler implements ReadHandler {
        // 使用接口默认方法：所有数据类型都不记录
    }

    /**
     * 关联任务事件：仅作为原生回调占位，不做统计。
     */
    private static final class IgnoreAssociationInformation implements AssociationInformation {

        @Override
        public void taskStart(TaskType taskType, FunctionCode function, UByte seq) {
            // 无统计需求
        }

        @Override
        public void taskSuccess(TaskType taskType, FunctionCode function, UByte seq) {
            // 无统计需求
        }

        @Override
        public void taskFail(TaskType taskType, TaskError error) {
            // 无统计需求；读取失败通过 CompletableFuture 的异常暴露
        }

        @Override
        public void unsolicitedResponse(boolean isUnsolicited, UByte seq) {
            // 本模块不处理主动上报
        }
    }
}
