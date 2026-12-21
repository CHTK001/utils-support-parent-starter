package com.chua.common.support.network.ntp;

import lombok.Builder;
import lombok.Data;
import lombok.experimental.Accessors;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * NTP 配置。
 *
 * <p>同时用于 {@link NtpServer}（监听地址/端口、层级、参考时钟标识）
 * 与 {@link NtpClient}（查询超时、协议版本、默认服务端）。</p>
 *
 * <p>标准 NTP 使用 UDP 123 端口。绑定 123 需要相应权限（Linux 为 root），
 * 测试或受限环境可通过 {@code port} 改用高端口，客户端查询时指定相同端口即可。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Data
@Builder
@Accessors(chain = true)
public class NtpConfig {

    /**
     * 默认公共 NTP 服务端（按顺序尝试，前一个不可达才用下一个）。
     *
     * <p>选型口径：国内可用性优先、覆盖多个运营方，避免单点不可达；
     * 全是公开的 NTP 池/大厂时间服务，无需鉴权。可通过
     * {@link #getServers()} 整体替换，或用 {@link #getPossibleServers()} 追加优先级。</p>
     */
    public static final List<String> DEFAULT_SERVERS = Collections.unmodifiableList(Arrays.asList(
            "ntp.aliyun.com",
            "cn.pool.ntp.org",
            "time.windows.com",
            "pool.ntp.org"
    ));

    /**
     * 服务端绑定地址，默认 0.0.0.0（所有网卡）
     */
    @Builder.Default
    private String bindHost = "0.0.0.0";

    /**
     * 服务端监听端口。标准 NTP 为 123；0 表示由系统分配（仅建议测试使用）
     */
    @Builder.Default
    private int port = 123;

    /**
     * 客户端单次查询超时（毫秒）
     */
    @Builder.Default
    private long timeoutMillis = 5_000L;

    /**
     * NTP 协议版本（RFC 2030 为版本 4）
     */
    @Builder.Default
    private int version = 4;

    /**
     * 客户端校准的偏移阈值（毫秒）。
     *
     * <p>当 |offset| &gt; 该阈值时，{@link NtpClient} 判定为「拒绝校准」
     * （{@code verdict = OFFSET_EXCEEDED}，见 {@link NtpResult#isRefused()}），
     * 调用方不得把该结果的校准时间当作已采用值；实时偏移仍随结果返回供诊断。
     * 对齐 ntpd/chrony 与云端时间同步「时钟偏差过大就不做校准」的口径。</p>
     *
     * <p>{@code <= 0} 表示不限制（任何偏移都允许校准）。</p>
     */
    @Builder.Default
    private long maxOffsetMillis = 1_000L;

    /**
     * 客户端默认查询的服务端候选列表（按顺序尝试）。
     *
     * <p>为 null 或空时回落 {@link #DEFAULT_SERVERS}；显式设置则完全替换默认列表。</p>
     */
    @Builder.Default
    private List<String> servers = new ArrayList<>(DEFAULT_SERVERS);

    /**
     * 附加的候选服务端（排在 {@link #getServers()} 之后尝试）。
     *
     * <p>用于「默认列表不满足、但也不想丢掉默认」的场景。</p>
     */
    @Builder.Default
    private List<String> additionalServers = new ArrayList<>();

    /**
     * 服务端层级（stratum）：1 = 主时钟（如 GPS/原子钟），2 起为次级同步源
     */
    @Builder.Default
    private int stratum = 2;

    /**
     * 服务端参考时钟标识：层级 1 时为 ASCII 助记符（如 GPS），
     * 层级 2+ 时通常为上级 NTP 服务器 IPv4 地址；默认 LOCL（本地时钟）
     */
    @Builder.Default
    private String referenceId = "LOCL";

    /**
     * 判定一次偏移是否在可校准阈值内（客户端守卫）。
     *
     * @param offsetMillis 本机相对服务端的时钟偏移（毫秒，可为负）
     * @return true 表示偏移可接受（或未配置阈值）；false 表示超出 {@link #getMaxOffsetMillis()}
     */
    public boolean isOffsetAcceptable(long offsetMillis) {
        return maxOffsetMillis <= 0 || Math.abs(offsetMillis) <= maxOffsetMillis;
    }

    /**
     * 取本次查询的候选服务端列表：{@code servers}（空则用默认）在前、
     * {@code additionalServers} 在后，去重且忽略空白项。
     *
     * @return 候选列表，永不为 null；极端情况下（全部为空）回落 {@link #DEFAULT_SERVERS}
     */
    public List<String> getPossibleServers() {
        List<String> candidates = new ArrayList<>();
        addAll(candidates, null == servers || servers.isEmpty() ? DEFAULT_SERVERS : servers);
        addAll(candidates, additionalServers);
        if (candidates.isEmpty()) {
            candidates.addAll(DEFAULT_SERVERS);
        }
        return candidates;
    }

    /**
     * 追加非空且未出现过的候选。
     *
     * @param target 目标列表
     * @param source 来源列表，可为 null
     */
    private static void addAll(List<String> target, List<String> source) {
        if (null == source) {
            return;
        }
        for (String item : source) {
            if (null == item || item.trim().isEmpty()) {
                continue;
            }
            String host = item.trim();
            if (!target.contains(host)) {
                target.add(host);
            }
        }
    }
}
