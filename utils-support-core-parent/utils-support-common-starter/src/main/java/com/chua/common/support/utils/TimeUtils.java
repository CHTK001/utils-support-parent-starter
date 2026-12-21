package com.chua.common.support.utils;

import com.chua.common.support.lang.cmd.CmdExecutors;
import com.chua.common.support.lang.cmd.CmdResult;
import com.chua.common.support.lang.cmd.OsFamily;
import com.chua.common.support.network.ntp.NtpClient;
import com.chua.common.support.network.ntp.NtpConfig;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.TimeUnit;

/**
 * 时间工具：查询时间、NTP 校时（含真正落地的系统时钟同步）。
 *
 * <p>NTP 存在的意义就是「让服务器时间对齐」——只算出偏移却要人去手工调，等于没做。
 * 本类提供只读查询与两个直接校时入口，作用范围是<b>当前服务器自身</b>；集群由每台节点
 * 各自调用同一入口，不在本类做节点发现、广播或集中调度：</p>
 *
 * <table border="1">
 *   <caption>能力与系统时钟写入</caption>
 *   <tr><th>方法</th><th>做什么</th><th>是否改系统时间</th></tr>
 *   <tr><td>{@link #nowMillis()}</td><td>读当前毫秒时间戳</td><td>否</td></tr>
 *   <tr><td>{@link #now()}</td><td>读当前带时区时间</td><td>否</td></tr>
 *   <tr><td>{@link #ntpOffset()} / {@link #ntpOffset(String)}</td>
 *       <td>查询 NTP 服务器与本机的偏移（只读）</td><td>否</td></tr>
 *   <tr><td>{@link #syncTime()} / {@link #syncTime(String)}</td>
 *       <td><b>把本机系统时间对齐到 NTP</b></td><td><b>是</b></td></tr>
 * </table>
 *
 * <h2>写入入口的语义</h2>
 * <ul>
 *   <li><b>API 上分开</b>：{@code ntpOffset()} 只读，{@code syncTime()} 才写；
 *       随手写个 {@code getTime()} 不会误改时钟。</li>
 *   <li><b>无参 / 单地址入口直接校时</b>：这是 NTP 的常规用途。时钟差几分钟、几小时也应能校正，
 *       不会因为 {@link NtpConfig} 的 1000ms 巡检阈值被拒绝。多台服务器各自调用本入口即可统一到
 *       同一时间源；是否调用、何时调用由各节点自己的启动或运维流程决定。</li>
 *   <li><b>要权限</b>：Windows 改时间需管理员，Linux/macOS 需 root（或 CAP_SYS_TIME）。
 *       权限不足时把系统真实报错原样抛出，不静默失败。</li>
 *   <li><b>副作用真实存在</b>：证书有效期校验、日志时序、数据库时间戳、分布式锁 TTL、
 *       构建缓存判定都依赖系统时间；一次大幅回拨可能让「尚未生效」的证书突然有效，
 *       也可能让别处的超时逻辑判定错乱。</li>
 * </ul>
 *
 * <h2>平台落地方式</h2>
 * <table border="1">
 *   <caption>各平台设置系统时间的方式</caption>
 *   <tr><th>平台</th><th>方式</th><th>要求</th></tr>
 *   <tr><td>Windows</td><td>JDK FFM 直调 kernel32 {@code SetSystemTime}</td><td>管理员</td></tr>
 *   <tr><td>Linux</td><td>{@code date --set=<yyyy-MM-dd HH:mm:ss.SSS>}</td><td>root</td></tr>
 *   <tr><td>macOS</td><td>{@code sudo -n date -u 0102030405.05}（月日时分年.秒）</td>
 *       <td>root（免交互 sudo）</td></tr>
 * </table>
 *
 * <h2>用法</h2>
 * <pre>{@code
 * // 只读：看差多少
 * long offset = TimeUtils.ntpOffset();                 // 用内置默认 NTP 池
 * long offset2 = TimeUtils.ntpOffset("ntp.aliyun.com"); // 指定服务器
 *
 * // 写入：真正把本机时间对齐（需要权限）
 * TimeUtils.syncTime();                              // 默认服务器
 * TimeUtils.syncTime("192.168.1.10");                // 指定内网 NTP
 * TimeUtils.syncTime("192.168.1.10:123");            // 指定地址与端口
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
public final class TimeUtils {

    /**
     * 设置系统时间的命令超时（秒）。
     */
    private static final long COMMAND_TIMEOUT_SECONDS = 15L;

    /**
     * Win32 SYSTEMTIME 结构的内存布局（8 个 WORD，共 16 字节）。
     *
     * <p>字段顺序：wYear / wMonth / wDayOfWeek / wDay / wHour / wMinute / wSecond / wMilliseconds。</p>
     */
    private static final MemoryLayout SYSTEMTIME_LAYOUT = MemoryLayout.structLayout(
            ValueLayout.JAVA_SHORT.withName("wYear"),
            ValueLayout.JAVA_SHORT.withName("wMonth"),
            ValueLayout.JAVA_SHORT.withName("wDayOfWeek"),
            ValueLayout.JAVA_SHORT.withName("wDay"),
            ValueLayout.JAVA_SHORT.withName("wHour"),
            ValueLayout.JAVA_SHORT.withName("wMinute"),
            ValueLayout.JAVA_SHORT.withName("wSecond"),
            ValueLayout.JAVA_SHORT.withName("wMilliseconds")
    );

    /**
     * FILETIME 的 100ns 纪元偏移：1601-01-01 至 1970-01-01。
     */
    private static final long WINDOWS_EPOCH_OFFSET_100NS = 116_444_736_000_000_000L;

    /**
     * FILETIME 结构布局（两个 DWORD：low / high）。
     */
    private static final MemoryLayout FILETIME_LAYOUT = MemoryLayout.structLayout(
            ValueLayout.JAVA_INT.withName("dwLowDateTime"),
            ValueLayout.JAVA_INT.withName("dwHighDateTime")
    );

    /**
     * Linux 下传给 {@code date --set=} 的时间格式（带回毫秒）。
     */
    private static final DateTimeFormatter UNIX_DATE_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

    /**
     * macOS 下 {@code date} 接受的「月日时分年.秒」格式。
     */
    private static final DateTimeFormatter MAC_SET_FORMAT =
            DateTimeFormatter.ofPattern("MMddHHmmyyyy.ss");

    private TimeUtils() {
    }

    // ------------------------------------------------------------------
    // 只读
    // ------------------------------------------------------------------

    /**
     * 当前毫秒时间戳。
     *
     * @return 毫秒时间戳
     */
    public static long nowMillis() {
        return System.currentTimeMillis();
    }

    /**
     * 当前时间（系统默认时区）。
     *
     * @return 带时区的时间
     */
    public static ZonedDateTime now() {
        return ZonedDateTime.now();
    }

    /**
     * 当前时间（指定时区）。
     *
     * @param zoneId 时区
     * @return 带时区的时间
     */
    public static ZonedDateTime now(ZoneId zoneId) {
        return ZonedDateTime.now(zoneId == null ? ZoneId.systemDefault() : zoneId);
    }

    /**
     * 用内置默认 NTP 池查询本机时钟偏移（<b>只读，不改系统时间</b>）。
     *
     * <p>候选服务器见 {@link NtpConfig#DEFAULT_SERVERS}，按序故障转移。</p>
     *
     * @return NTP 相对本机的偏移（毫秒；正数表示本机落后）
     * @throws IOException 全部候选都不可达
     */
    public static long ntpOffset() throws IOException {
        try (NtpClient client = new NtpClient(NtpConfig.builder()
                .maxOffsetMillis(0L)
                .build())) {
            return client.queryOffset();
        }
    }

    /**
     * 用指定 NTP 服务器查询本机时钟偏移（<b>只读，不改系统时间</b>）。
     *
     * @param address NTP 服务器地址；可写 {@code host}、{@code host:port}
     * @return NTP 相对本机的偏移（毫秒；正数表示本机落后）
     * @throws IOException 服务器不可达或响应非法
     */
    public static long ntpOffset(String address) throws IOException {
        HostPort hp = HostPort.parse(address, 123);
        try (NtpClient client = new NtpClient(NtpConfig.builder()
                .maxOffsetMillis(0L)
                .build())) {
            return client.query(hp.host, hp.port).getOffsetMillis();
        }
    }

    // ------------------------------------------------------------------
    // 写入：真正设置系统时间
    // ------------------------------------------------------------------

    /**
     * 用内置默认 NTP 池把本机系统时间对齐（<b>会修改系统时间</b>）。
     *
     * <p>无论服务器时间与本机相差几秒、几分钟还是几小时，都会直接对齐。</p>
     *
     * @return 实际生效的偏移（毫秒；正数表示本机原本落后、被前拨）
     * @throws IOException         NTP 查询失败
     * @throws ClockSyncException  设置系统时间失败（含权限不足）
     */
    public static long syncTime() throws IOException {
        return sync(null, 123);
    }

    /**
     * 用指定 NTP 服务器把本机系统时间对齐（<b>会修改系统时间</b>）。
     *
     * @param address NTP 服务器地址；可写 {@code host}、{@code host:port}
     * @return 实际生效的偏移（毫秒；正数表示本机原本落后、被前拨）
     * @throws IOException         NTP 查询失败
     * @throws ClockSyncException  设置系统时间失败（含权限不足）
     */
    public static long syncTime(String address) throws IOException {
        HostPort hp = HostPort.parse(address, 123);
        return sync(hp.host, hp.port);
    }

    /**
     * 执行一次 NTP 查询并直接对齐系统时间。
     *
     * @param host NTP 主机；null/空白表示走内置候选列表
     * @param port NTP 端口
     * @return 实际生效的偏移（服务端时间减本机时间）
     * @throws IOException NTP 查询失败
     */
    private static long sync(String host, int port) throws IOException {
        NtpClient.NtpResult result;
        try (NtpClient client = new NtpClient(NtpConfig.builder()
                .maxOffsetMillis(0L)
                .build())) {
            result = (null == host || host.trim().isEmpty())
                    ? client.query()
                    : client.query(host, port > 0 ? port : 123);
        }

        // result.serverTimeMillis 锚定在 t3（收到响应时）；用「当前本机时间 + 稳定 offset」
        // 得到此刻的服务端时间，避免校时落后一个写入耗时。
        long targetMillis = Math.addExact(System.currentTimeMillis(), result.getOffsetMillis());
        setSystemTimeMillis(targetMillis);

        long applied = result.getOffsetMillis();
        log.info("NTP 校时完成: 服务器时间={}, 偏移={}ms, rtt={}ms",
                Instant.ofEpochMilli(targetMillis), applied, result.getDelayMillis());
        return applied;
    }

    /**
     * 把系统时间设置为指定毫秒时间戳（<b>会修改系统时间</b>）。
     *
     * <p>这是最底层的设置入口，不做 NTP 查询也不做偏移门禁——调用方必须自己明确目标时间。
     * 需要「跟 NTP 对齐」请用 {@link #syncTime()}。</p>
     *
     * <p><b>为什么 Windows 走 FFM 而不是 {@code Set-Date}</b>：{@code Set-Date} 要拉起一个
     * PowerShell 进程，实测单次 2.1 秒（冷启动更久），且只接受<b>秒级</b>时间字面量——
     * 对 NTP 校时（秒级以下精度）完全不够，偏移会被进程开销吃掉。
     * 改用 kernel32!{@code SetSystemTime}（JDK FFM 直调，零依赖零进程开销，毫秒精度）。</p>
     *
     * <p><b>回读校验为什么不用 {@code System.currentTimeMillis()}</b>：
     * JVM 的时钟源在系统时钟被修改后<b>不会立即同步</b>（实测系统已 +2.7s，JVM 读数仍是原值）。
     * 用 JVM 读数校验会把成功判成失败、把还原基准算错，从而让时间越跑越偏。
     * 因此这里用与「设置」同一套底层手段回读。</p>
     *
     * @param epochMillis 目标时间（毫秒时间戳）
     * @throws ClockSyncException 权限不足、调用失败或设置后回读偏差仍大于 5 秒
     */
    static void setSystemTimeMillis(long epochMillis) {
        OsFamily os = OsFamily.current();
        ZonedDateTime target = Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault());

        if (os == OsFamily.WINDOWS) {
            setWindowsSystemTime(epochMillis);
        } else {
            String[] command = buildSetTimeCommand(os, target);
            CmdResult result = CmdExecutors.execute(command, COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!result.isSuccess()) {
                throw new ClockSyncException("设置系统时间失败（" + os + "）: 退出码=" + result.getExitCode()
                        + ", stderr=" + abbreviate(result.getStderr())
                        + "；Linux/macOS 需 root");
            }
        }

        // 回读校验：用与设置同一套底层手段读真实系统时间
        long actual = readSystemTimeMillis(os);
        long drift = Math.abs(actual - epochMillis);
        // 阈值 5 秒：容忍「设置」与「回读」之间系统时钟的正常流逝（Unix 的 date 只到秒级，
        // Windows 的 FFM 虽到毫秒，但读回本身仍有几毫秒）。更小的阈值会把成功判成失败。
        if (drift > 5_000L) {
            throw new ClockSyncException("设置系统时间后回读偏差为 " + drift + "ms（目标 " + target
                    + "，实际 " + Instant.ofEpochMilli(actual) + "），"
                    + "可能有更高优先级的授时服务在纠正时钟，或权限不足未生效");
        }
    }

    /**
     * 用 kernel32!SetSystemTime 设置 Windows 系统时间（FFM，毫秒精度）。
     *
     * @param epochMillis 目标时间（UTC 毫秒）
     * @throws ClockSyncException 符号解析失败或 API 返回失败（通常是权限不足）
     */
    private static void setWindowsSystemTime(long epochMillis) {
        try (Arena arena = Arena.ofConfined()) {
            Linker linker = Linker.nativeLinker();
            SymbolLookup kernel32 = SymbolLookup.libraryLookup("kernel32", arena);
            MemorySegment setSystemTime = kernel32.find("SetSystemTime")
                    .orElseThrow(() -> new ClockSyncException(
                            "kernel32 未导出 SetSystemTime，无法设置系统时间"));

            // SetSystemTime 接收 UTC 的 SYSTEMTIME
            ZonedDateTime utc = Instant.ofEpochMilli(epochMillis).atZone(ZoneOffset.UTC);
            MemorySegment systemTime = arena.allocate(SYSTEMTIME_LAYOUT);
            systemTime.set(ValueLayout.JAVA_SHORT, 0, (short) utc.getYear());
            systemTime.set(ValueLayout.JAVA_SHORT, 2, (short) utc.getMonthValue());
            // SYSTEMTIME.wDayOfWeek 忽略（可填 0），wDay = 当月第几天
            systemTime.set(ValueLayout.JAVA_SHORT, 6, (short) utc.getDayOfMonth());
            systemTime.set(ValueLayout.JAVA_SHORT, 8, (short) utc.getHour());
            systemTime.set(ValueLayout.JAVA_SHORT, 10, (short) utc.getMinute());
            systemTime.set(ValueLayout.JAVA_SHORT, 12, (short) utc.getSecond());
            systemTime.set(ValueLayout.JAVA_SHORT, 14,
                    (short) (utc.getNano() / 1_000_000));

            int ok = (int) linker.downcallHandle(
                            setSystemTime,
                            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS))
                    .invokeExact(systemTime);
            if (ok == 0) {
                throw new ClockSyncException("SetSystemTime 调用失败（通常是无管理员权限），"
                        + "Windows 需以管理员身份运行本进程");
            }
        } catch (ClockSyncException e) {
            throw e;
        } catch (Throwable e) {
            throw new ClockSyncException("通过 kernel32!SetSystemTime 设置系统时间失败: " + e.getMessage(), e);
        }
    }

    /**
     * 用与设置同一套底层手段读取真实系统时间（毫秒时间戳）。
     *
     * <p>刻意不用 {@code System.currentTimeMillis()}：JVM 进程内的时钟源在系统时钟被修改后
     * 不会立即同步，读到的仍是旧值。</p>
     *
     * <p>包内可见，供测试用同一口径取基准（避免测试用 JVM 时钟做还原基准导致越跑越偏）。</p>
     *
     * @param os 操作系统族
     * @return 系统时间（毫秒时间戳）
     * @throws ClockSyncException 读取失败
     */
    static long readSystemTimeMillis(OsFamily os) {
        if (os == OsFamily.WINDOWS) {
            return readWindowsSystemTime();
        }
        String[] command;
        if (os == OsFamily.MACOS) {
            command = new String[]{"date", "-u", "+%s"};
        } else {
            // 秒级精度足够做「是否生效」的门禁（阈值 5 秒）
            command = new String[]{"date", "+%s"};
        }
        CmdResult result = CmdExecutors.execute(command, COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        String stdout = result.getStdout();
        if (!result.isSuccess() || null == stdout || stdout.trim().isEmpty()) {
            throw new ClockSyncException("读取系统时间失败（" + os + "）: 退出码=" + result.getExitCode()
                    + ", stderr=" + abbreviate(result.getStderr()));
        }
        String text = stdout.trim().split("\\R")[0].trim();
        try {
            // date +%s 给的是秒
            return Long.parseLong(text) * 1000L;
        } catch (NumberFormatException e) {
            throw new ClockSyncException("系统时间输出无法解析: " + abbreviate(text), e);
        }
    }

    /**
     * 用 kernel32!GetSystemTimePreciseAsFileTime（缺省回退 GetSystemTimeAsFileTime）
     * 读取 Windows 系统时间（FFM）。
     *
     * <p>与 {@code System.currentTimeMillis()} 的区别：后者读 JVM 进程内时钟源，
     * 系统时钟被改后不会立即同步；本方法直接读操作系统的 FILETIME。</p>
     *
     * @return 系统时间（UTC 毫秒）
     * @throws ClockSyncException 符号解析或调用失败
     */
    private static long readWindowsSystemTime() {
        try (Arena arena = Arena.ofConfined()) {
            Linker linker = Linker.nativeLinker();
            SymbolLookup kernel32 = SymbolLookup.libraryLookup("kernel32", arena);
            MemorySegment reader = kernel32.find("GetSystemTimePreciseAsFileTime")
                    .or(() -> kernel32.find("GetSystemTimeAsFileTime"))
                    .orElseThrow(() -> new ClockSyncException(
                            "kernel32 未导出 GetSystemTimePreciseAsFileTime/GetSystemTimeAsFileTime，无法读取系统时间"));

            MemorySegment fileTime = arena.allocate(FILETIME_LAYOUT);
            linker.downcallHandle(reader, FunctionDescriptor.ofVoid(ValueLayout.ADDRESS))
                    .invokeExact(fileTime);
            long low = fileTime.get(ValueLayout.JAVA_INT, 0) & 0xFFFF_FFFFL;
            long high = fileTime.get(ValueLayout.JAVA_INT, 4) & 0xFFFF_FFFFL;
            long ticks = (high << 32) | low;
            return Math.floorDiv(ticks - WINDOWS_EPOCH_OFFSET_100NS, 10_000L);
        } catch (ClockSyncException e) {
            throw e;
        } catch (Throwable e) {
            throw new ClockSyncException("通过 kernel32 FILETIME 读取系统时间失败: "
                    + e.getMessage(), e);
        }
    }

    /**
     * 按平台构造设置系统时间的命令行。
     *
     * @param os     操作系统族
     * @param target 目标时间（系统默认时区）
     * @return 命令数组
     */
    private static String[] buildSetTimeCommand(OsFamily os, ZonedDateTime target) {
        if (os == OsFamily.MACOS) {
            // BSD date 的设置语法是「月日时分年」，且要 root
            return new String[]{
                    "sudo", "-n", "date", "-u", target.format(MAC_SET_FORMAT)
            };
        }
        // Linux/UNKNOWN 走 GNU date；--set= 比 -s 更能接受任何时区的日期文本而不被当成选项
        return new String[]{
                "date", "--set=" + target.format(UNIX_DATE_FORMAT)
        };
    }

    /**
     * 截断过长的命令输出，避免异常信息失控。
     *
     * @param text 原始输出
     * @return 截断后的文本
     */
    private static String abbreviate(String text) {
        if (null == text) {
            return "";
        }
        String trimmed = text.trim();
        return trimmed.length() <= 300 ? trimmed : trimmed.substring(0, 300) + "...";
    }

    /**
     * 时钟同步异常。
     *
     * <p>覆盖权限不足、系统命令失败、设置后回读仍偏差过大。</p>
     */
    public static class ClockSyncException extends RuntimeException {

        /**
         * 构造异常。
         *
         * @param message 异常信息
         */
        public ClockSyncException(String message) {
            super(message);
        }

        /**
         * 构造异常。
         *
         * @param message 异常信息
         * @param cause   原因
         */
        public ClockSyncException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * {@code host[:port]} 解析结果。
     */
    private static final class HostPort {

        /**
         * 主机。
         */
        private final String host;

        /**
         * 端口。
         */
        private final int port;

        /**
         * 构造。
         *
         * @param host 主机
         * @param port 端口
         */
        private HostPort(String host, int port) {
            this.host = host;
            this.port = port;
        }

        /**
         * 解析 {@code host} 或 {@code host:port}；null/空白返回 (null, defaultPort)。
         *
         * @param address     地址
         * @param defaultPort 默认端口
         * @return 解析结果
         */
        static HostPort parse(String address, int defaultPort) {
            if (null == address || address.trim().isEmpty()) {
                return new HostPort(null, defaultPort);
            }
            String text = address.trim();
            int colon = text.lastIndexOf(':');
            // 排除 IPv6 字面量（形如 [::1] 或多个冒号）的情况，交给上层按主机处理
            if (colon > 0 && text.indexOf(':') == colon) {
                String portText = text.substring(colon + 1);
                try {
                    int parsed = Integer.parseInt(portText);
                    if (parsed > 0 && parsed <= 65535) {
                        return new HostPort(text.substring(0, colon), parsed);
                    }
                } catch (NumberFormatException ignored) {
                    // 不是端口，按完整地址当主机
                }
            }
            return new HostPort(text, defaultPort);
        }
    }
}
