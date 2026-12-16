package com.chua.payment.wallet.support;

import com.chua.payment.wallet.WalletAccountSnapshot;
import com.chua.payment.wallet.WalletLogEntry;
import com.chua.payment.wallet.WalletStore;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * 内存版钱包存储：用于门户测试、无持久化场景与迁移期对照。
 *
 * <p>语义与 {@link WalletStore} 契约保持一致：条件更新不满足时返回空、变更返回库内最新快照。
 * <b>它不是生产实现</b>——没有事务与跨进程并发控制，仅供单进程使用。</p>
 *
 * @author CH
 * @since 4.0.0
 */
public final class InMemoryWalletStore implements WalletStore {

    private final Map<String, Account> accounts = new ConcurrentHashMap<>();

    private final List<WalletLogEntry> logs = new CopyOnWriteArrayList<>();

    private final AtomicLong ids = new AtomicLong();

    @Override
    public Optional<WalletAccountSnapshot> find(long merchantId, long userId) {
        return Optional.ofNullable(accounts.get(key(merchantId, userId))).map(Account::snapshot);
    }

    @Override
    public WalletAccountSnapshot requireOrCreate(long merchantId, long userId) {
        return accounts.computeIfAbsent(key(merchantId, userId),
                ignored -> new Account(ids.incrementAndGet(), merchantId, userId)).snapshot();
    }

    @Override
    public Optional<WalletAccountSnapshot> addAvailable(long merchantId, long userId, BigDecimal delta) {
        Account account = accounts.get(key(merchantId, userId));
        if (account == null) {
            return Optional.empty();
        }
        synchronized (account) {
            BigDecimal next = account.available.add(delta);
            if (next.compareTo(BigDecimal.ZERO) < 0) {
                return Optional.empty();
            }
            account.available = WalletAccountSnapshot.scale(next);
            account.updatedAt = LocalDateTime.now();
            return Optional.of(account.snapshot());
        }
    }

    @Override
    public Optional<WalletAccountSnapshot> moveAvailableToFrozen(long merchantId, long userId, BigDecimal amount) {
        Account account = accounts.get(key(merchantId, userId));
        if (account == null) {
            return Optional.empty();
        }
        synchronized (account) {
            if (account.available.compareTo(amount) < 0) {
                return Optional.empty();
            }
            account.available = WalletAccountSnapshot.scale(account.available.subtract(amount));
            account.frozen = WalletAccountSnapshot.scale(account.frozen.add(amount));
            account.updatedAt = LocalDateTime.now();
            return Optional.of(account.snapshot());
        }
    }

    @Override
    public Optional<WalletAccountSnapshot> moveFrozenToAvailable(long merchantId, long userId, BigDecimal amount) {
        Account account = accounts.get(key(merchantId, userId));
        if (account == null) {
            return Optional.empty();
        }
        synchronized (account) {
            if (account.frozen.compareTo(amount) < 0) {
                return Optional.empty();
            }
            account.frozen = WalletAccountSnapshot.scale(account.frozen.subtract(amount));
            account.available = WalletAccountSnapshot.scale(account.available.add(amount));
            account.updatedAt = LocalDateTime.now();
            return Optional.of(account.snapshot());
        }
    }

    @Override
    public Optional<WalletAccountSnapshot> deductFrozen(long merchantId, long userId, BigDecimal amount) {
        Account account = accounts.get(key(merchantId, userId));
        if (account == null) {
            return Optional.empty();
        }
        synchronized (account) {
            if (account.frozen.compareTo(amount) < 0) {
                return Optional.empty();
            }
            account.frozen = WalletAccountSnapshot.scale(account.frozen.subtract(amount));
            account.updatedAt = LocalDateTime.now();
            return Optional.of(account.snapshot());
        }
    }

    @Override
    public boolean hasLog(long merchantId, long userId, String bizType, String bizNo) {
        return logs.stream().anyMatch(entry -> entry.merchantId() == merchantId
                && entry.userId() == userId
                && entry.bizType().equals(bizType)
                && entry.bizNo().equals(bizNo));
    }

    @Override
    public void appendLog(WalletLogEntry entry) {
        logs.add(entry);
    }

    @Override
    public <T> T inTransaction(Supplier<T> work) {
        return work.get();
    }

    /**
     * 已写入的流水（按写入顺序），供断言与对照使用。
     *
     * @return 流水列表副本
     */
    public List<WalletLogEntry> logs() {
        return new ArrayList<>(logs);
    }

    /**
     * 按业务类型过滤流水。
     *
     * @param bizType 业务类型
     * @return 命中流水
     */
    public List<WalletLogEntry> logsOf(String bizType) {
        return logs.stream().filter(entry -> entry.bizType().equals(bizType)).toList();
    }

    /**
     * 直接设置账户余额（仅用于测试造数）。
     *
     * @param merchantId 商户标识
     * @param userId     用户标识
     * @param available  可用余额
     * @param frozen     冻结余额
     * @return 账户快照
     */
    public WalletAccountSnapshot seed(long merchantId, long userId, BigDecimal available, BigDecimal frozen) {
        Account account = accounts.computeIfAbsent(key(merchantId, userId),
                ignored -> new Account(ids.incrementAndGet(), merchantId, userId));
        synchronized (account) {
            account.available = WalletAccountSnapshot.scale(available);
            account.frozen = WalletAccountSnapshot.scale(frozen);
            account.updatedAt = LocalDateTime.now();
            return account.snapshot();
        }
    }

    /**
     * 停用账户（仅用于测试）。
     *
     * @param merchantId 商户标识
     * @param userId     用户标识
     */
    public void disable(long merchantId, long userId) {
        Account account = accounts.get(key(merchantId, userId));
        if (account != null) {
            synchronized (account) {
                account.status = 0;
            }
        }
    }

    private static String key(long merchantId, long userId) {
        return merchantId + ":" + userId;
    }

    /**
     * 可变账户状态；所有变更都在实例锁内完成，保证条件更新的原子性。
     */
    private static final class Account {

        private final long id;

        private final long merchantId;

        private final long userId;

        private final LocalDateTime createdAt = LocalDateTime.now();

        private BigDecimal available = WalletAccountSnapshot.zero();

        private BigDecimal frozen = WalletAccountSnapshot.zero();

        private int status = WalletAccountSnapshot.STATUS_ENABLED;

        private LocalDateTime updatedAt = createdAt;

        private Account(long id, long merchantId, long userId) {
            this.id = id;
            this.merchantId = merchantId;
            this.userId = userId;
        }

        private WalletAccountSnapshot snapshot() {
            return new WalletAccountSnapshot(id, merchantId, userId, available, frozen, status,
                    createdAt, updatedAt);
        }
    }
}
