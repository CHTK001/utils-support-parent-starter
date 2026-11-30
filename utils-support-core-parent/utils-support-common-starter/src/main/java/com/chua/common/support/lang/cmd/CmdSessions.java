package com.chua.common.support.lang.cmd;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 命令会话注册表。
 *
 * <p>会话不随命令结束而消失：终态会话会在这里保留一段时间，供调用方事后回放输出、
 * 查询退出码或做审计。保留策略有两条边界，避免长期运行的服务无限堆积对象：</p>
 *
 * <ol>
 *     <li><strong>空闲 TTL</strong>：终态会话在结束 {@code idleTtlMillis} 毫秒后被移除；</li>
 *     <li><strong>数量上限</strong>：超过 {@code maxSessions} 时先淘汰最旧的终态会话，
 *     仍然超限才关闭并淘汰最旧的活动会话。</li>
 * </ol>
 *
 * <p>实现类在拉起进程后应调用 {@link #register(CmdSession)} 完成登记；
 * 调用方通过 {@link #get(String)}、{@link #list()} 取回会话。
 * 所有方法线程安全。</p>
 *
 * @author CH
 * @since 2026/11/30
 */
public final class CmdSessions {

    /**
     * 默认空闲存活时间：5 分钟。
     */
    public static final long DEFAULT_IDLE_TTL_MILLIS = TimeUnit.MINUTES.toMillis(5);

    /**
     * 默认会话数量上限。
     */
    public static final int DEFAULT_MAX_SESSIONS = 256;

    /**
     * 全局默认注册表。
     */
    private static final CmdSessions DEFAULT = new CmdSessions(DEFAULT_IDLE_TTL_MILLIS, DEFAULT_MAX_SESSIONS);

    /**
     * 终态会话的空闲存活时间（毫秒）。
     */
    private final long idleTtlMillis;

    /**
     * 会话数量上限。
     */
    private final int maxSessions;

    /**
     * 会话表：键为 {@link CmdSession#id()}。
     */
    private final Map<String, CmdSession> sessions = new ConcurrentHashMap<>();

    /**
     * 构造自定义保留策略的注册表。
     *
     * @param idleTtlMillis 终态会话空闲存活时间，不允许为负；{@code 0} 表示终态后立即移除
     * @param maxSessions   会话数量上限，必须大于 {@code 0}
     */
    public CmdSessions(long idleTtlMillis, int maxSessions) {
        if (idleTtlMillis < 0) {
            throw new IllegalArgumentException("Idle TTL must not be negative");
        }
        if (maxSessions <= 0) {
            throw new IllegalArgumentException("Max sessions must be positive");
        }
        this.idleTtlMillis = idleTtlMillis;
        this.maxSessions = maxSessions;
    }

    /**
     * 获取全局默认注册表。
     *
     * @return 默认注册表
     */
    public static CmdSessions instance() {
        return DEFAULT;
    }

    /**
     * 登记一个会话。
     *
     * <p>登记前会先执行一次清理：过期终态会话被移除，超出上限时按「终态优先、旧者优先」
     * 淘汰。淘汰活动会话会先调用 {@link CmdSession#close()}，该方法可能阻塞到进程退出，
     * 因此本方法不应在持有其它锁时调用。</p>
     *
     * @param session 会话，不允许为 {@code null}
     * @return 被登记的会话
     */
    public CmdSession register(CmdSession session) {
        Objects.requireNonNull(session, "Session must not be null");
        evictExpired();
        evictOverflow(maxSessions - 1);
        sessions.put(session.id(), session);
        return session;
    }

    /**
     * 按标识查找会话。
     *
     * @param id 会话标识
     * @return 会话；不存在或已被淘汰时返回 {@code null}
     */
    public CmdSession get(String id) {
        if (id == null || id.isEmpty()) {
            return null;
        }
        evictExpired();
        return sessions.get(id);
    }

    /**
     * 列出当前保留的会话，按启动时间升序排列。
     *
     * @return 不可变会话列表
     */
    public List<CmdSession> list() {
        evictExpired();
        List<CmdSession> result = new ArrayList<>(sessions.values());
        result.sort(Comparator.comparingLong(CmdSession::startTimeMillis));
        return List.copyOf(result);
    }

    /**
     * 获取当前保留的会话数量（含终态）。
     *
     * @return 会话数量
     */
    public int size() {
        return sessions.size();
    }

    /**
     * 获取活动会话数量（{@link CmdSessionState#isActive()} 为 {@code true}）。
     *
     * @return 活动会话数量
     */
    public int activeCount() {
        int count = 0;
        for (CmdSession session : sessions.values()) {
            if (session.state().isActive()) {
                count++;
            }
        }
        return count;
    }

    /**
     * 移除会话并关闭它。
     *
     * @param id 会话标识
     * @return 此前存在并已关闭返回 {@code true}
     */
    public boolean remove(String id) {
        if (id == null || id.isEmpty()) {
            return false;
        }
        CmdSession session = sessions.remove(id);
        if (session == null) {
            return false;
        }
        session.close();
        return true;
    }

    /**
     * 关闭并移除全部会话。
     *
     * <p>应用关闭时应调用本方法，确保没有遗留的子进程。单个会话关闭失败不会中断其余会话的清理。</p>
     */
    public void closeAll() {
        List<CmdSession> snapshot = new ArrayList<>(sessions.values());
        sessions.clear();
        for (CmdSession session : snapshot) {
            try {
                session.close();
            } catch (RuntimeException ignored) {
                // 关闭失败不阻断其余会话清理，会话本身已从注册表移除
            }
        }
    }

    /**
     * 主动执行一次保留策略清理：移除过期终态会话，并把数量压回上限以内。
     */
    public void cleanup() {
        evictExpired();
        evictOverflow(maxSessions);
    }

    /**
     * 移除空闲超过 TTL 的终态会话。
     */
    private void evictExpired() {
        long deadline = idleTtlMillis == 0 ? Long.MAX_VALUE : System.currentTimeMillis() - idleTtlMillis;
        List<CmdSession> expired = new ArrayList<>();
        for (CmdSession session : sessions.values()) {
            if (!session.state().isTerminal()) {
                continue;
            }
            long end = session.endTimeMillis();
            if (end > 0 && end <= deadline) {
                expired.add(session);
            }
        }
        for (CmdSession session : expired) {
            if (sessions.remove(session.id(), session)) {
                session.close();
            }
        }
    }

    /**
     * 把会话数量压到 {@code limit} 以内。
     *
     * <p>淘汰顺序：终态会话优先（结束早的先淘汰），其次活动会话（启动早的先淘汰）。
     * 淘汰活动会话会触发关闭，保证被移除的会话不会有残留进程。</p>
     *
     * @param limit 目标上限
     */
    private void evictOverflow(int limit) {
        if (sessions.size() <= limit) {
            return;
        }
        List<CmdSession> candidates = new ArrayList<>(sessions.values());
        candidates.sort(Comparator
                .comparing((CmdSession session) -> !session.state().isTerminal())
                .thenComparingLong(session -> session.state().isTerminal()
                        ? session.endTimeMillis()
                        : session.startTimeMillis()));
        for (CmdSession session : candidates) {
            if (sessions.size() <= limit) {
                return;
            }
            if (sessions.remove(session.id(), session)) {
                session.close();
            }
        }
    }
}
