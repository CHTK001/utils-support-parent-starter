package com.chua.sonnetdb.support.client;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;

/**
 * SonnetDB 远程轻事务会话（服务端 {@code /sql/transactions} 端点封装）。
 *
 * <p>生命周期：{@code beginTransaction()} → {@code sql(...)}（可多次）→ {@code commit()} /
 * {@code rollback()}。服务端把「事务内语句」与「终态」分开：语句走
 * {@code POST /v1/db/{db}/sql/transactions/{id}/sql}（NDJSON 响应，与普通 SQL 同形），
 * 终态走 {@code .../commit|rollback}（成功 204）。</p>
 *
 * <p>边界（服务端合同）：轻事务只覆盖同一数据库内多张关系表的
 * {@code INSERT/UPDATE/DELETE} 与受支持的关系 DDL；measurement/文档写入、嵌套事务与跨库事务
 * 不在范围内；{@code Serializable} 是乐观提交校验，冲突返回
 * {@code table_serialization_conflict}，需重新 BEGIN 后重试。</p>
 *
 * <p>本类非线程安全：一个事务句柄应由单线程串行使用。{@link #close()} 在事务仍处于 active 时
 * 尽力 rollback（失败只告警，不抛出）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class SonnetdbTransaction implements AutoCloseable {

    /**
     * 日志
     */
    private static final Logger LOG = LoggerFactory.getLogger(SonnetdbTransaction.class);

    /**
     * 服务端终态：active
     */
    public static final String STATE_ACTIVE = "active";

    /**
     * 所属客户端
     */
    private final SonnetdbClient client;

    /**
     * 数据库名
     */
    private final String database;

    /**
     * 服务端事务 id
     */
    private final String id;

    /**
     * 协商的隔离级别
     */
    private final SonnetdbIsolation isolation;

    /**
     * 本地视图的终态（active/commit/rollback/unknown）
     */
    private volatile String state = STATE_ACTIVE;

    /**
     * 句柄是否已关闭
     */
    private volatile boolean closed;

    /**
     * 构造（由 {@link SonnetdbClient#beginTransaction(SonnetdbIsolation)} 调用）。
     *
     * @param client    客户端
     * @param database  数据库名
     * @param id        服务端事务 id
     * @param isolation 协商的隔离级别
     */
    SonnetdbTransaction(SonnetdbClient client, String database, String id, SonnetdbIsolation isolation) {
        this.client = Objects.requireNonNull(client, "client");
        this.database = Objects.requireNonNull(database, "database");
        this.id = Objects.requireNonNull(id, "id");
        this.isolation = isolation == null ? SonnetdbIsolation.READ_COMMITTED : isolation;
    }

    /**
     * 服务端事务 id。
     *
     * @return 事务 id
     */
    public String id() {
        return id;
    }

    /**
     * 协商的隔离级别。
     *
     * @return 隔离级别
     */
    public SonnetdbIsolation isolation() {
        return isolation;
    }

    /**
     * 本地视图的终态（初值 {@code active}，commit/rollback 后更新）。
     *
     * @return 终态名
     */
    public String state() {
        return state;
    }

    /**
     * 是否仍可提交语句。
     *
     * @return 未关闭且服务端终态为 active 返回 true
     */
    public boolean isActive() {
        return !closed && STATE_ACTIVE.equals(state);
    }

    /**
     * 在事务内执行一条语句。
     *
     * @param statement SQL 语句
     * @return 执行结果（与普通 SQL 同形）
     * @throws IllegalStateException 句柄已关闭或事务已结束
     * @throws SonnetdbException     服务端拒绝（含 {@code transaction_completed}）
     */
    public SonnetdbSqlResult sql(String statement) {
        ensureUsable();
        try {
            return client.transactionSql(database, id, statement);
        } catch (SonnetdbException e) {
            refreshAfterTerminal(e);
            throw e;
        }
    }

    /**
     * 在事务内执行一条写入语句并返回影响行数。
     *
     * @param statement SQL 语句
     * @return 影响行数（服务端未回报时按 0 处理）
     */
    public int execute(String statement) {
        return Math.max(sql(statement).recordsAffected(), 0);
    }

    /**
     * 提交事务（幂等：本地已终态时直接返回）。
     *
     * @throws SonnetdbException 服务端拒绝（如 {@code transaction_completed}）
     */
    public void commit() {
        finish("commit");
    }

    /**
     * 回滚事务（幂等：本地已终态时直接返回）。
     *
     * @throws SonnetdbException 服务端拒绝（如 {@code transaction_completed}）
     */
    public void rollback() {
        finish("rollback");
    }

    /**
     * 从服务端刷新终态。
     *
     * @return 服务端终态名（active/commit/rollback/unknown）
     */
    public String refreshState() {
        String current = client.transactionState(database, id);
        this.state = current;
        return current;
    }

    /**
     * 关闭句柄：事务仍 active 时尽力回滚，失败只告警。
     */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (!STATE_ACTIVE.equals(state)) {
            return;
        }
        try {
            client.transactionFinish(database, id, "rollback");
            state = "rollback";
        } catch (RuntimeException e) {
            LOG.warn("[SonnetDB] 事务 {} 关闭时回滚失败（可能已由服务端回收）: {}", id, e.getMessage());
        }
    }

    // ==================== 内部 ====================

    /**
     * 提交 / 回滚。
     *
     * @param action commit 或 rollback
     */
    private void finish(String action) {
        ensureOpen();
        if (!STATE_ACTIVE.equals(state)) {
            return;
        }
        try {
            client.transactionFinish(database, id, action);
            state = action;
        } catch (SonnetdbException e) {
            refreshAfterTerminal(e);
            throw e;
        }
    }

    /**
     * 服务端回报终态冲突时刷新本地视图（不改写异常）。
     *
     * @param error 服务端异常
     */
    private void refreshAfterTerminal(SonnetdbException error) {
        if (!"transaction_completed".equals(error.errorCode())
                && !"transaction_missing".equals(error.errorCode())) {
            return;
        }
        try {
            refreshState();
        } catch (RuntimeException ignored) {
            // 刷新失败不掩盖原始业务异常
        }
    }

    /**
     * 断言句柄未关闭。
     */
    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("SonnetDB 事务句柄已关闭: " + id);
        }
    }

    /**
     * 断言句柄未关闭且事务仍 active。
     */
    private void ensureUsable() {
        ensureOpen();
        if (!STATE_ACTIVE.equals(state)) {
            throw new IllegalStateException("SonnetDB 事务已结束（" + state + "），拒绝继续提交语句: " + id);
        }
    }
}
