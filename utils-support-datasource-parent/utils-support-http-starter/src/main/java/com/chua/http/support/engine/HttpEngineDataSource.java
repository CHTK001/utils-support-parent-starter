package com.chua.http.support.engine;

import com.chua.common.support.lang.datasource.dialect.Dialect;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;

import java.util.Objects;

/**
 * HTTP Engine 数据源封装：一行配置对应一个 SQL-over-HTTP 网关。
 *
 * <p>底层源是 {@link HttpDataTransfer}（传输通道），方言默认按 MySQL 语义
 * （调用方可通过 {@link #setDialect(Dialect)} 覆盖为 sqlserver/oracle 等分页方言）。</p>
 */
public class HttpEngineDataSource implements EngineDataSource<HttpDataTransfer> {

    private final String name;
    private final HttpDataParamterParser.ParsedDataSource parsed;
    private final String url;
    private Dialect dialect;
    private HttpDataTransfer transfer;
    private int tunnelPort;
    private volatile boolean closed;

    /**
     * 构造数据源封装。
     *
     * @param name 数据源名称
     * @param parsed 已解析的连接参数
     * @param dialect 方言（null 时按 mysql 修复）
     */
    public HttpEngineDataSource(String name, HttpDataParamterParser.ParsedDataSource parsed, Dialect dialect) {
        this.name = Objects.requireNonNull(name, "name 不能为 null");
        this.parsed = Objects.requireNonNull(parsed, "parsed 不能为 null");
        this.url = joinUrl(parsed);
        this.dialect = dialect != null ? dialect : Dialect.require("mysql");
        this.transfer = new HttpDataTransfer(parsed);
    }

    private static String joinUrl(HttpDataParamterParser.ParsedDataSource parsed) {
        String base = parsed.baseUrl();
        String db = parsed.database();
        return db == null || db.isEmpty() ? base : base + "/" + db;
    }

    /** 已解析的连接参数。 */
    public HttpDataParamterParser.ParsedDataSource parsed() {
        return parsed;
    }

    /** 当前传输通道（关闭后返回已关闭实例，调用前由引擎判活）。 */
    public HttpDataTransfer transfer() {
        return transfer;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public HttpDataTransfer getSource() {
        return transfer;
    }

    @Override
    @SuppressWarnings("unchecked")
    public EngineDataSource<HttpDataTransfer> setSource(Object source) {
        throw new UnsupportedOperationException("运行期不支持替换数据源对象，请重新调用 addDataSource 注册新数据源");
    }

    @Override
    public Dialect getDialect() {
        return dialect;
    }

    @Override
    public EngineDataSource<HttpDataTransfer> setDialect(Dialect dialect) {
        if (dialect != null) {
            this.dialect = dialect;
        }
        return this;
    }

    @Override
    public String url() {
        return url;
    }

    @Override
    public String username() {
        return parsed.username();
    }

    @Override
    public String password() {
        return parsed.password();
    }

    @Override
    public String database() {
        return parsed.database();
    }

    @Override
    public int tunnelPort() {
        return tunnelPort;
    }

    @Override
    public EngineDataSource<HttpDataTransfer> setTunnelPort(int tunnelPort) {
        this.tunnelPort = tunnelPort;
        return this;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (transfer != null) {
            transfer.close();
        }
    }
}
