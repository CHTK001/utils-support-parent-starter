package com.chua.datalake.support.cdc.capture;

import java.util.List;
import java.util.function.Consumer;

/**
 * 被动采集器（CDC 捕获）的启动参数。
 *
 * <p>只用纯 JDBC 连接信息 + 表定位 + 列顺序，不带任何框架/台账实体：
 * 上层（datapool）负责从自己的台账里取出口令与库名，本契约只描述「怎么连、监听哪张表」。</p>
 *
 * <p>事件与位点回调放在这里而不是 {@code open} 的额外参数：方法参数超过 3 个收敛成对象，
 * 且两者都是「一次捕获会话固定不变」的配置，随会话生命周期走。</p>
 *
 * @param jdbcUrl            JDBC URL（实现自行解析主机/端口/库；口令不进 URL）
 * @param username           账号
 * @param password           明文口令
 * @param database           监听的库名，可为空（空表示只按表名匹配）
 * @param table              监听表名（裸表名；与 {@code database} 组合成 {@code 库.表} 过滤）
 * @param columns            源表列名，按表定义顺序（行像按此顺序解释）
 * @param startPosition      续读起点，格式与 {@link CdcCapture#readPosition} 一致；空 = 从当前位置
 * @param serverId           复制身份标识（MySQL binlog 需要，其它实现可忽略），0 表示由实现生成
 * @param connectTimeoutMillis 建连等待上限（毫秒）
 * @param eventHandler       行事件消费者（实现必须按顺序投递）
 * @param checkpointHandler  位点回调：每条事件成功投递后回传当前位点；可为 null
 * @author CH
 * @since 4.0.0.51
 */
public record CdcCaptureSpec(String jdbcUrl,
                             String username,
                             String password,
                             String database,
                             String table,
                             List<String> columns,
                             String startPosition,
                             int serverId,
                             long connectTimeoutMillis,
                             Consumer<CdcChangeEvent> eventHandler,
                             Consumer<String> checkpointHandler) {

    /**
     * 紧凑构造器：列顺序不可变，缺省给空列表。
     */
    public CdcCaptureSpec {
        columns = columns == null ? List.of() : List.copyOf(columns);
    }

    /**
     * 监听表定位串：有库名时 {@code 库.表}，否则裸表名。
     *
     * @return 表过滤串，表名为空时返回空串
     */
    public String tableRef() {
        if (table == null || table.isBlank()) {
            return "";
        }
        if (database == null || database.isBlank()) {
            return table.trim();
        }
        return database.trim() + "." + table.trim();
    }
}
