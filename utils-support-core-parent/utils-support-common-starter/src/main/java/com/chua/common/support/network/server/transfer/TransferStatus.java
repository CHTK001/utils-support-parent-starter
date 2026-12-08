package com.chua.common.support.network.server.transfer;

import java.time.Instant;

/**
 * 传输状态快照。
 *
 * @author CH
 * @since 4.0.0.51
 * @param activeConnections 当前活跃连接数
 * @param transferredBytes  已传输字节数
 * @param errorCount        错误计数
 * @param lastActivity      最近活跃时间
 * @param lastError         最近错误信息
 */
public record TransferStatus(int activeConnections, long transferredBytes, long errorCount,
                            Instant lastActivity, String lastError) {

    /**
     * 空状态。
     *
     * @return 全零/空的状态快照
     */
    public static TransferStatus empty() {
        return new TransferStatus(0, 0L, 0L, null, null);
    }
}
