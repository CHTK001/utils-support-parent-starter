package com.chua.common.support.lang.datasource.engine.cdc;

import java.util.Map;
import java.util.Set;

/**
 * 变更数据捕获（CDC）引擎契约：按数据源连接信息探测可用性、订阅行变更、读取位点。
 *
 * <p>SPI 扩展点：别名为数据库协议名（{@code mysql} / {@code postgresql} / {@code sqlserver} …），
 * 实现在对应 starter（如 {@code utils-support-debezium-starter} 的 Debezium 实现），
 * 经 {@code META-INF/extensions/com.chua.common.support.lang.datasource.engine.cdc.CdcEngine} 登记。
 * {@code Engine} 子类不直接实现本接口——接入方式是把数据源的协议名解析给本扩展点，
 * 由 {@code Engine#cdcEngine()} 按协议名取实现，保证 JDBC 子类零改动。</p>
 *
 * <h2>能力语义</h2>
 * <ul>
 *   <li>{@link com.chua.common.support.lang.datasource.engine.Engine#supportsCdc()} 只回答
 *       「本协议是否有实现可解析」，不回答服务端是否已开启 binlog/WAL——后者看 {@link #probe}；</li>
 *   <li>{@link #probe} 是只读探测：允许建连查系统变量，不建复制连接、不订阅、不改服务端配置；</li>
 *   <li>{@link #subscribe} 启动失败必须抛异常，不能静默返回假就绪。</li>
 * </ul>
 */
public interface CdcEngine {

    /**
     * 捕获方式标识（如 {@code mysql-binlog}）。
     *
     * @return 捕获方式标识（非空）
     */
    String kind();

    /**
     * 是否接管该数据库产品（按连接串协议名或产品名路由，大小写不敏感）。
     *
     * @param protocol 协议名（如 {@code mysql}），可为空
     * @return 接管返回 true
     */
    boolean supports(String protocol);

    /**
     * 探测服务端 CDC 条件（只读：建连查变量，不订阅、不改配置）。
     *
     * @param jdbcUrl  JDBC 连接串（由 {@code JdbcUrl.parse} 解析后传入 host/port/database）
     * @param username 用户名
     * @param password 密码（可空）
     * @param options  附加探测参数（可空，按实现读取）
     * @return 探测结果（非 null）；连不上返回不可用并给出原因，不抛异常
     */
    CdcCapability probe(String jdbcUrl, String username, String password, Map<String, Object> options);

    /**
     * 订阅指定库表的行变更。
     *
     * @param jdbcUrl  JDBC 连接串
     * @param username 用户名
     * @param password 密码（可空）
     * @param tables   要订阅的表（{@code 库.表} 或裸表名）；空表示整库
     * @param fromPosition 起始位点（空表示从当前位点开始）
     * @param handler  事件回调（非空）
     * @throws Exception 启动失败（连不上 / 权限不足 / 未开 binlog）时抛出
     */
    void subscribe(String jdbcUrl, String username, String password,
                   Set<String> tables, String fromPosition, CdcHandler handler) throws Exception;

    /**
     * 停止订阅并释放资源（幂等）。
     */
    void stop();

    /**
     * 当前位点（订阅推进到哪了）；未订阅或无位点时返回 null。
     *
     * @return 位点字符串
     */
    String position();
}
