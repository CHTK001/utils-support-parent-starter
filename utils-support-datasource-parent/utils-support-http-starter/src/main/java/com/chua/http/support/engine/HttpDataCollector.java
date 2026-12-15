package com.chua.http.support.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * HTTP 采集器：负责把一条 SQL 的执行结果按批次拉齐，不解析行字段、不映射实体。
 *
 * <p>采集语义只做三件事：发查询、失败时按既定策略有限重试（重试在传输层）、
 * 把多页/多批原始行顺序拼成一次完整结果。字段类型与实体映射交给
 * {@link HttpDataConverter}，信封结构交给 {@link HttpDataParser}。</p>
 */
public final class HttpDataCollector {

    private final HttpDataTransfer transfer;

    public HttpDataCollector(HttpDataTransfer transfer) {
        this.transfer = Objects.requireNonNull(transfer, "transfer 不能为 null");
    }

    /**
     * 采集一次查询的全部行。
     *
     * @param parsed 已解析的 SQL 与绑定值
     * @return 解析后的行模型
     */
    public HttpDataParser.ParsedResult collectQuery(HttpDataParamterParser.ParsedSql parsed) {
        Objects.requireNonNull(parsed, "parsed 不能为 null");
        List<Object> wire = HttpDataConverter.toWireParams(parsed.params());
        HttpDataTransfer.RawResponse raw = transfer.query(parsed.sql(), wire);
        return HttpDataParser.parseQuery(raw);
    }

    /**
     * 采集一次更新的受影响行数。
     */
    public int collectUpdate(HttpDataParamterParser.ParsedSql parsed) {
        Objects.requireNonNull(parsed, "parsed 不能为 null");
        List<Object> wire = HttpDataConverter.toWireParams(parsed.params());
        HttpDataTransfer.RawResponse raw = transfer.execute(parsed.sql(), wire);
        return HttpDataParser.parseAffected(raw);
    }

    /**
     * 采集一次批量写入的每组受影响行数。
     */
    public int[] collectBatch(String sql, List<Object[]> batchParams) {
        Objects.requireNonNull(sql, "sql 不能为 null");
        List<List<Object>> wireBatch = new ArrayList<>();
        if (batchParams != null) {
            for (Object[] ps : batchParams) {
                List<Object> one = new ArrayList<>();
                if (ps != null) {
                    for (Object p : ps) {
                        one.add(HttpDataConverter.toWireValue(p));
                    }
                }
                wireBatch.add(one);
            }
        }
        HttpDataTransfer.RawResponse raw = transfer.batch(sql, wireBatch);
        return HttpDataParser.parseBatch(raw);
    }
}
