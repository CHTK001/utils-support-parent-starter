package com.chua.datasource.support.engine;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.datasource.dialect.SqlName;
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor;
import com.chua.common.support.lang.datasource.engine.wrapper.Condition;
import com.chua.common.support.lang.datasource.engine.wrapper.DeleteSql;
import com.chua.common.support.lang.datasource.engine.wrapper.LambdaDeleteWrapper;
import com.chua.common.support.lang.datasource.engine.wrapper.LambdaQueryWrapper;
import com.chua.common.support.lang.datasource.engine.wrapper.LambdaUpdateWrapper;
import com.chua.common.support.lang.datasource.engine.wrapper.UpdateSql;
import com.chua.common.support.lang.datasource.page.Page;
import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.datasource.support.engine.store.HeapTableStore;
import com.chua.datasource.support.engine.store.TableStore;
import com.chua.datasource.support.engine.MemorySqlAst.DeletePlan;
import com.chua.datasource.support.engine.MemorySqlAst.DmlPlan;
import com.chua.datasource.support.engine.MemorySqlAst.InsertPlan;
import com.chua.datasource.support.engine.MemorySqlAst.UpdatePlan;
import com.chua.datasource.support.wrapper.EngineDeleteWrapper;
import com.chua.datasource.support.wrapper.EngineQueryWrapper;
import com.chua.datasource.support.wrapper.EngineUpdateWrapper;
import lombok.extern.slf4j.Slf4j;

import java.lang.invoke.MethodHandle;
import java.lang.reflect.Field;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.chua.common.support.utils.CollectionUtils;

/**
 * 内存引擎实现，基于 并发哈希映射 提供表级别的轻量数据存储与查询。
 * <p>
 * 支持二级索引加速等值查询（{@code =} 条件走索引，否则回退全表扫描）。
 * 通过 SPI 注册为 {@code "memory"}，可作为单元测试或无持久化场景下的默认 Engine。
 * </p>
 *
 * <p><b>并发语义</b>：表数据（{@code dataStores}）与二级索引（{@code indexes}）
     * 均通过安全发布供多个线程读取；索引在本地构建完成后一次发布。
     * 写入与索引重建互斥，写入前后均失效目标表索引，查询热路径不取得该互斥锁。
     * 读取端校验索引所属行集合的身份，未命中时自动回退全表扫描。
 * 但单表内部的复合操作（如「先查再改」）不构成原子单元，需要原子性时
 * 请由调用方自行加锁或在事务上下文中使用。</p>
 *
 * <h2>容量保护（默认关闭，逐层放行）</h2>
 * <p>内存引擎是终端引擎：数据只存在于本进程堆内，「不缓存」等于「数据不存在」。
 * 因此容量闸不做静默截断，只有两种口径——<b>拒绝</b>（默认）或<b>降级到回落引擎</b>（显式开启）。</p>
 * <ol>
 *   <li><b>总开关</b> {@value #GUARD_ENABLED_PROPERTY}（默认 {@code false}）：
 *       关闭时不产生任何行为变化，{@link #store} / {@link #insert} / 原生 DML 全部保持原有语义。</li>
 *   <li><b>实例开关</b> {@link #setGuardEnabled(boolean)}：运行期可开可关；
 *       关闭只影响后续判定，已降级的表仍由回落引擎承载（需 {@link #clearBypass(String)} 才回到内存）。</li>
 *   <li><b>上限</b>：{@value #MAX_ROWS_PROPERTY}（单表，默认 {@value #DEFAULT_MAX_ROWS}）、
 *       {@value #MAX_TOTAL_ROWS_PROPERTY}（合计，默认 {@value #DEFAULT_MAX_TOTAL_ROWS}）、
 *       {@value #MAX_TABLES_PROPERTY}（表数，默认 {@value #DEFAULT_MAX_TABLES}）、
 *       {@value #TTL_SECONDS_PROPERTY}（空闲回收秒数，默认 {@value #DEFAULT_TTL_SECONDS} 即不回收）。
 *       {@code <=0} 表示该项不限制。合计与表数超限时<b>不逐出</b>：本引擎没有第二份数据来源，
 *       逐出即丢数据，与单表超限一样走「拒绝 / 降级」；唯一的例外是配置了回落引擎的降级模式下
 *       把最久未访问的表整体 spill 过去（见下一条）。</li>
 *   <li><b>超限动作</b>：默认抛 {@link IllegalArgumentException}（含表名、预计行数、上限）；
 *       {@value #BYPASS_ON_OVERFLOW_PROPERTY} 为 {@code true} 时把该表整体交接给
 *       {@link #setFallbackEngine(Engine)} 绑定的回落引擎，此后该表的读写全部走回落引擎，
 *       直到 {@link #clearBypass(String)} 清除旁路标记。</li>
 *   <li><b>回写</b>：{@link #restore()} 把内存表与旁路表按行参数化 INSERT 回写到回落引擎的物理库
 *       （追加语义，不去重、不清表）；{@link #restore(String)} 只回写单表。</li>
 * </ol>
 * <p>观测：{@link #stats()} 返回表数、合计行数、旁路表数与被拒 / 逐出 / 回收计数。</p>
 * <p><b>降级前置条件</b>：{@value #BYPASS_ON_OVERFLOW_PROPERTY} 只在绑定了回落引擎时才有意义，
 * 否则超限时抛 {@link IllegalStateException} 明确报告配置缺失，而不是静默丢数据。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi("memory")
public class InMemoryEngine extends AbstractEngine {

    /**
     * 索引用 null 占位，{@code ConcurrentHashMap} 不允许空键，处理 null 字段值
     */
    private static final Object NULL_IDX_KEY = new Object();

    /**
     * IN / NOT IN 的集合常量规模达到该值才复制成哈希结构，小集合线性扫描更快。
     */
    private static final int IN_SET_THRESHOLD = 8;

    /**
     * indexes
    */
    private final Map<String, TableIndex> indexes = new ConcurrentHashMap<>();

    /** 仅串行化写入与索引发布，不阻塞已发布索引上的读取。 */
    private final Object indexMutationLock = new Object();

    /** 索引与实际存储行集合绑定，防止换表期间读到其他版本的候选行。 */
    private record TableIndex(List<?> rows, Map<String, Map<Object, List<Object>>> fields) {
    }

    /** 预编译排序项：字段名 + 方向 + 取值句柄，比较器里只做取值与比较。 */
    private record OrderKey(String field, boolean desc, MethodHandle getter) {
    }

    /* ==================== 容量保护 ==================== */

    /** 容量保护总开关，默认 {@code false}（关闭时零行为变化）。 */
    public static final String GUARD_ENABLED_PROPERTY = "engine.memory.guard";

    /** 单表行数上限。 */
    public static final String MAX_ROWS_PROPERTY = "engine.memory.max-rows";

    /** 全部表合计行数上限。 */
    public static final String MAX_TOTAL_ROWS_PROPERTY = "engine.memory.max-total-rows";

    /** 表数量上限。 */
    public static final String MAX_TABLES_PROPERTY = "engine.memory.max-tables";

    /** 空闲回收秒数，{@code <=0} 表示不回收。 */
    public static final String TTL_SECONDS_PROPERTY = "engine.memory.ttl-seconds";

    /** 超限时是否降级到回落引擎，默认 {@code false}（直接拒绝并抛异常）。 */
    public static final String BYPASS_ON_OVERFLOW_PROPERTY = "engine.memory.bypass-on-overflow";

    /** 单表行数默认上限。 */
    public static final int DEFAULT_MAX_ROWS = 50000;

    /** 合计行数默认上限。 */
    public static final long DEFAULT_MAX_TOTAL_ROWS = 200000L;

    /** 表数默认上限。 */
    public static final int DEFAULT_MAX_TABLES = 64;

    /** 空闲回收默认值：不回收。 */
    public static final long DEFAULT_TTL_SECONDS = 0L;

    /* ==================== 表存储 ==================== */

    /**
     * 表存储实现系统属性，默认 {@code heap}（与历史行为一致）。
     * <p>可选 {@code mmap}：行序列化进内存映射文件，堆内只留偏移索引，
     * 目录由 {@code engine.memory.store.dir} 指定。</p>
     */
    public static final String TABLE_STORE_PROPERTY = "engine.memory.store";

    /** 默认表存储实现名。 */
    public static final String DEFAULT_TABLE_STORE = HeapTableStore.SPI_NAME;

    /** 容量保护总开关的当前值。 */
    private volatile boolean guardEnabled = booleanProperty(GUARD_ENABLED_PROPERTY, false);

    /** 单表行数上限，{@code <=0} 表示不限制。 */
    private volatile int maxRows = intProperty(MAX_ROWS_PROPERTY, DEFAULT_MAX_ROWS);

    /** 合计行数上限，{@code <=0} 表示不限制。 */
    private volatile long maxTotalRows = longProperty(MAX_TOTAL_ROWS_PROPERTY, DEFAULT_MAX_TOTAL_ROWS);

    /** 表数上限，{@code <=0} 表示不限制。 */
    private volatile int maxTables = intProperty(MAX_TABLES_PROPERTY, DEFAULT_MAX_TABLES);

    /** 空闲回收秒数，{@code <=0} 表示不回收。 */
    private volatile long ttlSeconds = longProperty(TTL_SECONDS_PROPERTY, DEFAULT_TTL_SECONDS);

    /** 超限是否降级到回落引擎。 */
    private volatile boolean bypassOnOverflow = booleanProperty(BYPASS_ON_OVERFLOW_PROPERTY, false);

    /** 降级承载方，未绑定时超限只能拒绝。 */
    private volatile Engine fallbackEngine;

    /** 保护 LRU 顺序、旁路集合与计数；与 {@link #indexMutationLock} 分离，读路径也能记账。 */
    private final Object guardLock = new Object();

    /** 表名 → 最近访问时刻（毫秒）；{@code accessOrder} 使迭代顺序即 LRU 顺序。 */
    private final Map<String, Long> lastAccess = new LinkedHashMap<>(16, 0.75f, true);

    /** 已交接给回落引擎的表名；并发集合，使热路径可在锁外做一次快速判别。 */
    private final Set<String> bypassedTables = ConcurrentHashMap.newKeySet();

    /** 被容量保护拒绝的写入次数。 */
    private long rejectedWrites;

    /** 因表数/合计行数超限而逐出的表数。 */
    private long evictedTables;

    /** 空闲超时回收的表数。 */
    private long expiredTables;

    /** 转入旁路（交接回落引擎）的次数。 */
    private long bypassTransitions;

    /** 累计成功回写的表数（{@link #restore()}）。 */
    private long restoredTables;

    /** 累计成功回写的行数（{@link #restore()}）。 */
    private long restoredRows;

    /** 单条 INSERT 语句最多携带的行数，避免超出数据库绑定参数上限。 */
    private static final int RESTORE_BATCH_ROWS = 500;

    /**
     * 容量保护快照。
     *
     * @param enabled          总开关当前值
     * @param tables           内存中表数
     * @param totalRows        内存中合计行数
     * @param bypassedTables   已旁路表数
     * @param rejectedWrites   被拒绝的写入次数
     * @param evictedTables    因合计超限逐出的表数
     * @param expiredTables    因空闲超时回收的表数
     * @param bypassTransitions 转入旁路的次数
     * @param restoredTables   累计回写的表数
     * @param restoredRows     累计回写的行数
     */
    public record GuardStats(boolean enabled, int tables, long totalRows, int bypassedTables,
                             long rejectedWrites, long evictedTables, long expiredTables,
                             long bypassTransitions, long restoredTables, long restoredRows) {
    }

    /**
     * 回写结果快照。
     *
     * @param tables  本次成功回写的表数
     * @param rows    本次成功回写的行数（按回落引擎返回的影响行数累计）
     * @param skipped 无行可写而跳过的表数
     */
    public record RestoreStats(int tables, long rows, int skipped) {
    }

    /* ==================== 表存储 ==================== */

    /**
     * 构造引擎并按系统属性配置表存储实现。
     *
     * <p>默认堆存储（{@value #DEFAULT_TABLE_STORE}），与历史行为一致；
     * 配置了 {@code mmap} 或实现类名以外的未知名字时，未知名字直接抛
     * {@link IllegalStateException}，不静默回退——容量诉求被悄悄降级比启动失败更难发现。</p>
     */
    public InMemoryEngine() {
        String configured = System.getProperty(TABLE_STORE_PROPERTY);
        if (configured != null && !configured.isBlank()
                && !DEFAULT_TABLE_STORE.equalsIgnoreCase(configured.trim())) {
            setTableStore(configured.trim());
        }
    }

    /**
     * 切换表存储实现（SPI 名），已装载的表数据整体迁移过去。
     *
     * @param name 存储实现名，如 {@code heap} / {@code mmap}
     * @return 当前引擎实例
     * @throws IllegalStateException 名字未命中任何实现
     */
    public InMemoryEngine setTableStore(String name) {
        Objects.requireNonNull(name, "name");
        TableStore target = ServiceProvider.of(TableStore.class).getExtension(name);
        if (target == null || !name.equalsIgnoreCase(target.name())) {
            throw new IllegalStateException("未知的引擎表存储实现: " + name
                    + "（已知: " + ServiceProvider.of(TableStore.class).getExtensions()
                    + "），请检查 META-INF/extensions 索引");
        }
        return setTableStore(target);
    }

    /**
     * 切换表存储实现，已装载的表数据整体迁移过去。
     *
     * <p>迁移期间摘除全部二级索引：索引与旧存储的行引用绑定，迁移后必须重建。</p>
     *
     * @param store 存储实现
     * @return 当前引擎实例
     */
    public InMemoryEngine setTableStore(TableStore store) {
        Objects.requireNonNull(store, "store");
        synchronized (indexMutationLock) {
            tableStoreMap.switchStore(store);
            indexes.clear();
        }
        return this;
    }

    /**
     * 当前表存储实现名。
     *
     * @return 实现名，如 {@code heap} / {@code mmap}
     */
    public String getTableStoreName() {
        return tableStoreMap.store().name();
    }

    /* ==================== 容量保护：判定 / 降级 / 观测 ==================== */

    /**
     * 容量准入判定。
     *
     * <p>总开关关闭时直接放行（零行为变化）；开启时在 {@link #guardLock} 内先回收空闲
     * 超时的表，再按「单表行数 → 表数 → 合计行数」的顺序判定本次写入。
     * 合计行数超限时只在绑定了回落引擎的降级模式下把最久未访问的表整体 spill 过去，
     * 否则一律拒绝——本引擎没有第二份数据来源，逐出即丢数据。</p>
     *
     * @param table    目标表名，{@code null} 直接放行
     * @param incoming 本次写入行数（{@code replace} 为 true 时是整表替换后的行数）
     * @param replace  是否整表替换（{@link #store} 为 true）
     * @return true 表示由本引擎承载；false 表示已交接给回落引擎
     * @throws IllegalArgumentException 超限且未开启降级
     * @throws IllegalStateException    超限、已开启降级但未绑定回落引擎
     */
    private boolean admit(String table, long incoming, boolean replace) {
        if (table == null) {
            return true;
        }
        // 已旁路的表即使总开关事后关闭也仍由回落引擎承载，否则两边各存一份会分裂数据
        if (!guardEnabled && bypassedTables.isEmpty()) {
            return true;
        }
        synchronized (guardLock) {
            if (bypassedTables.contains(table)) {
                return false;
            }
            if (!guardEnabled) {
                return true;
            }
            purgeExpiredLocked(table);

            long incomingRows = Math.max(incoming, 0L);
            long currentRows = tableRows(table);
            long singleAfter = replace ? incomingRows : currentRows + incomingRows;
            if (maxRows > 0 && singleAfter > maxRows) {
                return rejectOrBypass(table, singleAfter, "单表行数上限 " + maxRows);
            }

            boolean exists = dataStores.containsKey(table) || lastAccess.containsKey(table);
            if (maxTables > 0 && !exists && dataStores.size() + 1 > maxTables
                    && !shrinkTablesLocked(table)) {
                return rejectOrBypass(table, incomingRows, "表数上限 " + maxTables);
            }

            if (maxTotalRows > 0) {
                long projectedTotal = totalRowsLocked() - currentRows + incomingRows;
                while (projectedTotal > maxTotalRows) {
                    if (fallbackEngine == null) {
                        return rejectOrBypass(table, projectedTotal, "合计行数上限 " + maxTotalRows);
                    }
                    String victim = pollLruTableLocked(table);
                    if (victim == null) {
                        return rejectOrBypass(table, projectedTotal, "合计行数上限 " + maxTotalRows);
                    }
                    long victimRows = tableRows(victim);
                    spill(victim);
                    evictedTables++;
                    projectedTotal -= victimRows;
                }
            }
            lastAccess.put(table, System.currentTimeMillis());
            return true;
        }
    }

    /**
     * 超限处置：拒绝（默认）或把该表整体交接给回落引擎（降级模式）。
     *
     * @param table     目标表名
     * @param projected 预计行数，用于异常文案
     * @param limit     被突破的上限描述
     * @return 降级模式恒返回 false（表示由回落引擎承载）
     */
    private boolean rejectOrBypass(String table, long projected, String limit) {
        if (bypassOnOverflow) {
            if (fallbackEngine == null) {
                throw new IllegalStateException("内存引擎容量超限（表 " + table + "，预计 " + projected
                        + " 行，" + limit + "），已开启降级但未绑定回落引擎，"
                        + "请先调用 setFallbackEngine(Engine)");
            }
            spill(table);
            bypassTransitions++;
            return false;
        }
        rejectedWrites++;
        throw new IllegalArgumentException("内存引擎容量超限：表 " + table + "，预计 " + projected
                + " 行，超过" + limit + "；可调整上限，或绑定回落引擎后开启降级（"
                + BYPASS_ON_OVERFLOW_PROPERTY + "）");
    }

    /**
     * 在表数超限时按 LRU 顺序把表 spill 到回落引擎，腾出表位。
     *
     * @param keep 本次要写入的表名，不参与逐出
     * @return true 表示已腾出表位；false 表示无回落引擎或无表可逐出
     */
    private boolean shrinkTablesLocked(String keep) {
        if (fallbackEngine == null) {
            return false;
        }
        while (maxTables > 0 && dataStores.size() + 1 > maxTables) {
            String victim = pollLruTableLocked(keep);
            if (victim == null) {
                return false;
            }
            spill(victim);
            evictedTables++;
        }
        return true;
    }

    /**
     * 回收空闲超时的表：有回落引擎则先 spill 再摘除，否则直接丢弃并记账。
     *
     * @param keep 本次要写入的表名，不参与回收（否则写入目标会先被回收再被重建为空表）
     */
    private void purgeExpiredLocked(String keep) {
        long ttl = ttlSeconds;
        if (ttl <= 0 || lastAccess.isEmpty()) {
            return;
        }
        long deadline = System.currentTimeMillis() - ttl * 1000L;
        Iterator<Map.Entry<String, Long>> it = lastAccess.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Long> entry = it.next();
            Long accessAt = entry.getValue();
            if (accessAt == null || accessAt > deadline) {
                continue;
            }
            String table = entry.getKey();
            if (Objects.equals(table, keep)) {
                continue;
            }
            it.remove();
            if (!dataStores.containsKey(table)) {
                continue;
            }
            if (fallbackEngine != null) {
                spill(table);
            } else {
                dataStores.remove(table);
                invalidateIndexes(table);
            }
            expiredTables++;
        }
    }

    /**
     * 取最久未访问的表名并从 LRU 顺序表中移除（候选耗尽返回 null）。
     *
     * @param keep 本次要写入的表名，不参与逐出
     * @return 可逐出的表名，无候选时返回 null
     */
    private String pollLruTableLocked(String keep) {
        Iterator<Map.Entry<String, Long>> it = lastAccess.entrySet().iterator();
        while (it.hasNext()) {
            String name = it.next().getKey();
            if (Objects.equals(name, keep)) {
                continue;
            }
            it.remove();
            if (dataStores.containsKey(name)) {
                return name;
            }
        }
        // 总开关打开前装载的表没有 LRU 记录，退化为按存储键逐出
        for (String name : dataStores.keySet()) {
            if (!Objects.equals(name, keep)) {
                return name;
            }
        }
        return null;
    }

    /**
     * 把目标表的行整体交接给回落引擎，并标记为旁路。
     *
     * <p>顺序是「先写回落引擎再摘本地行」：回落引擎写入失败时本地数据仍在，
     * 不会出现两边都没有的窗口。</p>
     *
     * @param table 表名
     * @throws IllegalStateException 未绑定回落引擎
     */
    @SuppressWarnings("unchecked")
    private void spill(String table) {
        Engine target = fallbackEngine;
        if (target == null) {
            throw new IllegalStateException("内存引擎尝试把表交接给回落引擎，但未绑定回落引擎: " + table);
        }
        List<?> rows = dataStores.get(table);
        if (rows != null) {
            target.store(table, (List<Object>) rows);
        }
        dataStores.remove(table);
        invalidateIndexes(table);
        bypassedTables.add(table);
        lastAccess.remove(table);
    }

    /**
     * 记录一次表访问；总开关关闭时不产生任何行为变化。
     *
     * @param table 表名，{@code null} 忽略
     */
    private void touch(String table) {
        if (table == null || !guardEnabled) {
            return;
        }
        synchronized (guardLock) {
            if (!guardEnabled) {
                return;
            }
            purgeExpiredLocked(table);
            lastAccess.put(table, System.currentTimeMillis());
        }
    }

    /**
     * 获取回落引擎。
     *
     * @return 回落引擎
     * @throws IllegalStateException 未绑定回落引擎
     */
    private Engine fallback() {
        Engine engine = fallbackEngine;
        if (engine == null) {
            throw new IllegalStateException(
                    "内存引擎需要回落引擎承载该操作，但未绑定回落引擎，请先调用 setFallbackEngine(Engine)");
        }
        return engine;
    }

    /**
     * 获取可按 {@link AbstractEngine} 契约承载结构化读写的回落引擎。
     *
     * <p>包装器重载（{@code executeQuery(wrapper, ec)} / {@code executePage(wrapper, ec, pn, ps)} /
     * {@code queryCount(wrapper)}）与 {@link UpdateSql} / {@link DeleteSql} 只声明在
     * {@link AbstractEngine} 上，公共 {@link Engine} 契约没有这些入口；而且 {@link Engine}
     * 的同名默认实现会回调 {@code wrapper.list()} 打回本引擎，形成自调用死循环。
     * 因此委托前必须判别实现类型，不能对任意 {@code Engine} 实现做无条件强转。</p>
     *
     * @return 回落引擎
     * @throws IllegalStateException 未绑定回落引擎，或其实现不支持结构化读写
     */
    private AbstractEngine fallbackStructured() {
        Engine engine = fallback();
        if (engine instanceof AbstractEngine abstractEngine) {
            return abstractEngine;
        }
        throw new IllegalStateException("回落引擎不支持结构化读写：" + engine.getClass().getName()
                + "，请绑定 AbstractEngine 的实现");
    }

    /**
     * 指定表是否已交接给回落引擎。
     *
     * @param table 表名，{@code null} 返回 false
     * @return true 表示该表由回落引擎承载
     */
    public boolean isBypassed(String table) {
        if (table == null) {
            return false;
        }
        synchronized (guardLock) {
            return bypassedTables.contains(table);
        }
    }

    /**
     * 当前仍由本引擎持有的表名快照（不含旁路表）。
     *
     * @return 表名集合
     */
    public Set<String> memoryTables() {
        return new LinkedHashSet<>(dataStores.keySet());
    }

    /**
     * 当前已交接给回落引擎的表名快照。
     *
     * @return 表名集合
     */
    public Set<String> bypassedTables() {
        synchronized (guardLock) {
            return new LinkedHashSet<>(bypassedTables);
        }
    }

    /**
     * 清除旁路标记，使该表重新由本引擎承载。
     *
     * <p>只清标记、不动数据：旁路期间该表的行在回落引擎里，
     * 清除后调用方需重新 {@link #store} 装载内存副本（否则读走空表）。</p>
     *
     * <p><b>刻意不叫 {@code reload}</b>：{@code CachingEngine.reload(table)} 的语义是
     * 「淘汰本地副本、下次读按需重建」，与这里「先把表交还给本引擎」不同名不同义，
     * 共用同一方法名会让调用方误以为调用后数据已回到内存。</p>
     *
     * @param table 表名；{@code null} 表示清除全部旁路标记
     */
    public void clearBypass(String table) {
        synchronized (guardLock) {
            if (table == null) {
                bypassedTables.clear();
                lastAccess.clear();
                return;
            }
            bypassedTables.remove(table);
            lastAccess.put(table, System.currentTimeMillis());
        }
    }

    /**
     * 把全部内存表与旁路表回写到回落引擎（物理库）。
     *
     * <p>内存引擎的行只存在于本进程堆内：{@link #store} 与原生 INSERT 写的是本地表，
     * 降级时 {@link #spill} 也只是把行交给回落引擎的内存副本（如 {@code JdbcEngine.store}），
     * 只有原生 DML 才会落到物理库。因此需要一个显式的回写入口。</p>
     *
     * <p>回写口径：逐表按行生成参数化 {@code INSERT INTO ... VALUES (...)}，
     * 经 {@link Engine#executeSql(String, Object...)} 交给回落引擎执行；
     * 行可以是「列名 → 列值」映射，也可以是实体对象（按持久化字段摊平）。
     * 采用<b>追加</b>语义：不比对、不去重、不清空目标表，重复调用会产生重复行；
     * 目标表须由调用方先行建好（本方法不做 DDL）。</p>
     *
     * <p>回写不改变本引擎状态：内存表数据保留、旁路表仍由回落引擎承载；
     * 某表失败时带上已完成进度抛出，已写入的表不回滚（由调用方按报告处置）。</p>
     *
     * @return 回写统计
     * @throws IllegalStateException 未绑定回落引擎、回落引擎是本引擎自身，或回写失败
     */
    public RestoreStats restore() {
        Set<String> tables = memoryTables();
        synchronized (guardLock) {
            tables.addAll(bypassedTables);
        }
        return restoreTables(tables);
    }

    /**
     * 回写单表（内存表或旁路表）。
     *
     * @param table 表名
     * @return 回写统计
     * @throws IllegalArgumentException 表名非法或该表不在本引擎
     * @throws IllegalStateException    未绑定回落引擎或回写失败
     */
    public RestoreStats restore(String table) {
        if (table == null || table.isBlank()) {
            throw new IllegalArgumentException("表名不能为空");
        }
        if (!dataStores.containsKey(table) && !isBypassed(table)) {
            throw new IllegalArgumentException("表不存在于本引擎: " + table);
        }
        return restoreTables(Set.of(table));
    }

    /**
     * 按表逐个回写，单表失败时带上已完成进度抛出。
     *
     * @param tables 待回写的表名
     * @return 回写统计
     */
    private RestoreStats restoreTables(Collection<String> tables) {
        Engine target = fallback();
        if (target == this) {
            throw new IllegalStateException("回落引擎不能是本引擎自身，无法回写: " + getClass().getName());
        }
        int restored = 0;
        int skipped = 0;
        long rows = 0L;
        for (String table : tables) {
            List<?> source = restoreRows(table);
            if (source.isEmpty()) {
                skipped++;
                continue;
            }
            long affected;
            try {
                affected = writeBack(target, table, source);
            } catch (RuntimeException e) {
                throw new IllegalStateException("回写表 " + table + " 失败（已完成 " + restored
                        + " 张表 / " + rows + " 行）: " + e.getMessage(), e);
            }
            rows += affected;
            restored++;
        }
        synchronized (guardLock) {
            restoredTables += restored;
            restoredRows += rows;
        }
        return new RestoreStats(restored, rows, skipped);
    }

    /**
     * 取待回写的行快照：内存表优先，其次旁路表在回落引擎里的行。
     *
     * @param table 表名
     * @return 行快照，无行时返回空列表
     */
    private List<?> restoreRows(String table) {
        List<?> rows = dataStores.get(table);
        if (rows != null) {
            return Wraps.list(rows);
        }
        Engine target = fallbackEngine;
        if (target instanceof AbstractEngine abstractEngine) {
            rows = abstractEngine.dataStores.get(table);
        }
        return rows == null ? List.of() : Wraps.list(rows);
    }

    /**
     * 分批把行写成参数化 INSERT 并交给回落引擎执行。
     *
     * @param target 回落引擎
     * @param table  表名
     * @param rows   行快照
     * @return 回落引擎返回的影响行数合计
     */
    private long writeBack(Engine target, String table, List<?> rows) {
        String safeTable = SqlName.check(table, "表名");
        long affected = 0L;
        for (int from = 0; from < rows.size(); from += RESTORE_BATCH_ROWS) {
            int to = Math.min(from + RESTORE_BATCH_ROWS, rows.size());
            List<Map<String, Object>> chunk = Wraps.list(to - from);
            for (int i = from; i < to; i++) {
                chunk.add(restoreRow(rows.get(i)));
            }
            List<Object> params = Wraps.list();
            String sql = renderInsert(safeTable, chunk, params);
            affected += target.executeSql(sql, params.toArray(new Object[0]));
        }
        return affected;
    }

    /**
     * 把一行数据规整为「列名 → 列值」映射。
     *
     * <p>映射行直接取键值（键经列名白名单校验），实体行按持久化字段摊平——
     * 与 {@code AbstractEngine.entityRow} 同口径，避免两条回写路径产出不同列集。</p>
     *
     * @param row 行数据
     * @return 列值映射
     * @throws IllegalArgumentException 行不可回写（null、空映射、无可持久化字段）
     */
    private static Map<String, Object> restoreRow(Object row) {
        if (row instanceof Map<?, ?> map) {
            Map<String, Object> out = Wraps.linkedMap();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() == null) {
                    continue;
                }
                out.put(SqlName.checkSimple(String.valueOf(entry.getKey()), "列名"), entry.getValue());
            }
            if (out.isEmpty()) {
                throw new IllegalArgumentException("行数据为空映射，无法回写");
            }
            return out;
        }
        if (row == null) {
            throw new IllegalArgumentException("行数据为 null，无法回写");
        }
        Map<String, Object> out = Wraps.linkedMap();
        for (Field field : ReflectUtils.getPersistentFields(row.getClass())) {
            out.put(SqlName.checkSimple(field.getName(), "列名"), MethodCache.getValue(row, field.getName()));
        }
        if (out.isEmpty()) {
            throw new IllegalArgumentException("实体无可持久化字段: " + row.getClass().getName());
        }
        return out;
    }

    /**
     * 渲染多行 INSERT：列清单取所有行键的并集（首行列序优先），值全部以 {@code ?} 绑定。
     *
     * @param table  已校验的表名
     * @param rows   列值映射，至少一行
     * @param params 输出参数列表
     * @return INSERT 语句
     */
    private static String renderInsert(String table, List<Map<String, Object>> rows, List<Object> params) {
        List<String> columns = Wraps.list(rows.getFirst().keySet());
        for (Map<String, Object> row : rows) {
            for (String column : row.keySet()) {
                if (!columns.contains(column)) {
                    columns.add(column);
                }
            }
        }
        StringBuilder values = new StringBuilder();
        for (int i = 0; i < rows.size(); i++) {
            if (i > 0) {
                values.append(", ");
            }
            values.append('(');
            for (int j = 0; j < columns.size(); j++) {
                if (j > 0) {
                    values.append(", ");
                }
                values.append('?');
                params.add(rows.get(i).get(columns.get(j)));
            }
            values.append(')');
        }
        // table 由 SqlName.check 校验、columns 在 restoreRow 中逐个校验；值全部为 ? 绑定
        return "INSERT INTO " + table + " (" + String.join(", ", columns) + ") VALUES " + values;
    }

    /**
     * 容量保护快照。
     *
     * @return 状态快照
     */
    public GuardStats stats() {
        synchronized (guardLock) {
            return new GuardStats(guardEnabled, dataStores.size(), totalRowsLocked(),
                    bypassedTables.size(), rejectedWrites, evictedTables, expiredTables,
                    bypassTransitions, restoredTables, restoredRows);
        }
    }

    /**
     * 目标表当前行数（不存在按 0）。
     *
     * @param table 表名
     * @return 行数
     */
    private long tableRows(String table) {
        List<?> rows = dataStores.get(table);
        return rows == null ? 0L : rows.size();
    }

    /**
     * 内存中合计行数（须持有 {@link #guardLock}）。
     *
     * @return 合计行数
     */
    private long totalRowsLocked() {
        long total = 0L;
        for (List<?> rows : dataStores.values()) {
            total += rows == null ? 0L : rows.size();
        }
        return total;
    }

    /**
     * 读取布尔属性，非法/缺失回退默认值。
     *
     * @param key          属性名
     * @param defaultValue 默认值
     * @return 属性值
     */
    private static boolean booleanProperty(String key, boolean defaultValue) {
        String raw = System.getProperty(key);
        return raw == null || raw.isBlank() ? defaultValue : Boolean.parseBoolean(raw.trim());
    }

    /**
     * 读取整型属性，非法值回退默认值。
     *
     * @param key          属性名
     * @param defaultValue 默认值
     * @return 属性值
     */
    private static int intProperty(String key, int defaultValue) {
        try {
            String raw = System.getProperty(key);
            return raw == null || raw.isBlank() ? defaultValue : Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    /**
     * 读取长整型属性，非法值回退默认值。
     *
     * @param key          属性名
     * @param defaultValue 默认值
     * @return 属性值
     */
    private static long longProperty(String key, long defaultValue) {
        try {
            String raw = System.getProperty(key);
            return raw == null || raw.isBlank() ? defaultValue : Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    /**
     * 容量保护总开关当前值。
     *
     * @return true 表示启用容量保护
     */
    public boolean isGuardEnabled() {
        return guardEnabled;
    }

    /**
     * 运行期开关容量保护。关闭只影响后续判定，已旁路的表仍由回落引擎承载。
     *
     * @param guardEnabled true 开启
     * @return this
     */
    public InMemoryEngine setGuardEnabled(boolean guardEnabled) {
        this.guardEnabled = guardEnabled;
        return this;
    }

    /**
     * 设置单表行数上限，{@code <=0} 表示不限制。
     *
     * <p>收紧上限不回溯逐出已有数据，只影响后续写入判定。</p>
     *
     * @param maxRows 行数上限
     * @return this
     */
    public InMemoryEngine setMaxRows(int maxRows) {
        this.maxRows = maxRows;
        return this;
    }

    /**
     * 设置合计行数上限，{@code <=0} 表示不限制。
     *
     * @param maxTotalRows 合计行数上限
     * @return this
     */
    public InMemoryEngine setMaxTotalRows(long maxTotalRows) {
        this.maxTotalRows = maxTotalRows;
        return this;
    }

    /**
     * 设置表数上限，{@code <=0} 表示不限制。
     *
     * @param maxTables 表数上限
     * @return this
     */
    public InMemoryEngine setMaxTables(int maxTables) {
        this.maxTables = maxTables;
        return this;
    }

    /**
     * 设置空闲回收秒数，{@code <=0} 表示不回收。
     *
     * @param ttlSeconds 秒数
     * @return this
     */
    public InMemoryEngine setTtlSeconds(long ttlSeconds) {
        this.ttlSeconds = ttlSeconds;
        return this;
    }

    /**
     * 设置超限动作：拒绝（默认）或降级到回落引擎。
     *
     * <p>开启降级必须同时绑定回落引擎，否则超限时抛 {@link IllegalStateException}。</p>
     *
     * @param bypassOnOverflow true 表示超限时把表交接给回落引擎
     * @return this
     */
    public InMemoryEngine setBypassOnOverflow(boolean bypassOnOverflow) {
        this.bypassOnOverflow = bypassOnOverflow;
        return this;
    }

    /**
     * 绑定降级承载方。
     *
     * @param fallbackEngine 回落引擎，{@code null} 表示解绑
     * @return this
     */
    public InMemoryEngine setFallbackEngine(Engine fallbackEngine) {
        this.fallbackEngine = fallbackEngine;
        return this;
    }

    /** 写入与重建共用边界，finally 同时覆盖部分写入后抛异常的路径。 */
    private <T> T mutate(String table, Supplier<T> action) {
        synchronized (indexMutationLock) {
            invalidateIndexes(table);
            try {
                return action.get();
            } finally {
                invalidateIndexes(table);
            }
        }
    }

    /**
     * 存储
     *
     * <p>整体替换目标表数据后，旧索引指向的行集合作废，
     * 必须先摘除该表索引，避免 {@link #tryIndexLookup} 命中已失效的行引用。</p>
     *
     * <p>开启容量保护后，装载前先按整表替换口径判定容量：超限且未开启降级时
     * 抛 {@link IllegalArgumentException}；开启降级时整表交接给回落引擎。</p>
     */
    @Override
    public <T> Engine store(String name, List<T> data) {
        long incoming = data == null ? 0L : data.size();
        if (!admit(name, incoming, true)) {
            return fallback().store(name, data);
        }
        return mutate(name, () -> super.store(name, data));
    }

    /**
     * 为当前全部已存表构建二级索引，加速后续等值条件查询。
     *
     * <p><b>为什么改名</b>：{@code Engine#index()} 在契约上返回 {@code MetaIndex}
     * （索引元数据管理入口），而本方法返回 {@code this} 以支持链式调用，
     * 两者返回类型不可协变、语义也完全不同（本方法是「构建内存二级索引」，
     * 契约那个是「管理数据库索引对象」）。同名会让 {@code InMemoryEngine}
     * 无法同时满足契约，故本方法改名为 {@code buildIndexes()}。</p>
     *
     * @return 当前引擎实例
     */
    public InMemoryEngine buildIndexes() {
        synchronized (indexMutationLock) {
            for (Map.Entry<String, List<?>> e : dataStores.entrySet()) {
                buildIndex(e.getKey(), e.getValue());
            }
        }
        return this;
    }

    /**
     * 使指定表及其数据存储的二级索引失效。
     *
     * <p>索引按 {@code dataStores} 的实际键构建，而 {@link #getData} 在表名缺失时
     * 回退到 {@code "default"} 存储，因此两个键都需要摘除，缺一都会留下
     * 指向旧数据集的悬空索引。摘除后下次等值查询经 {@link #tryIndexLookup}
     * 未命中索引，自动回退全表扫描，不影响结果正确性。</p>
     *
     * @param table 表名
     */
    private void invalidateIndexes(String table) {
        indexes.remove(table);
        indexes.remove("default");
    }

    /**
     * 构建索引
     *
     * @param name 名称
     * @param data 数据
     */
    private <T> void buildIndex(String name, List<T> data) {
        if (CollectionUtils.isEmpty(data)) {
            return;
        }
        @SuppressWarnings("unchecked")
        List<Object> rows = (List<Object>) data;
        T first = data.getFirst();
        Map<String, Map<Object, List<Object>>> tableIdx = Wraps.map();
        List<String> fields = getGetters(first.getClass());
        for (Object row : rows) {
            for (String field : fields) {
                Object val = MethodCache.getValue(row, field);
                Map<Object, List<Object>> fieldIdx = tableIdx.computeIfAbsent(field, k -> Wraps.map());
                // null 字段值不能入 ConcurrentHashMap（空键 NPE），统一用占位键
                List<Object> idxRows = fieldIdx.get(val == null ? NULL_IDX_KEY : val);
                if (idxRows == null) {
                    idxRows = Wraps.list();
                    fieldIdx.put(val == null ? NULL_IDX_KEY : val, idxRows);
                }
                idxRows.add(row);
            }
        }
        indexes.put(name, new TableIndex(data, tableIdx));
    }

    /**
     * 获取Getters
     *
     * @param clazz clazz
     * @return 获取getters的结果
     */
    private static List<String> getGetters(Class<?> clazz) {
        List<String> fields = Wraps.list();
        for (var m : clazz.getMethods()) {
            if (m.getParameterCount() != 0 || m.getDeclaringClass() == Object.class) {
                continue;
            }
            String n = m.getName();
            if (n.startsWith("get") && n.length() > 3 && Character.isUpperCase(n.charAt(3))) {
                fields.add(Character.toLowerCase(n.charAt(3)) + n.substring(4));
            } else if (n.startsWith("is") && n.length() > 2 && Character.isUpperCase(n.charAt(2))) {
                fields.add(Character.toLowerCase(n.charAt(2)) + n.substring(3));
            } else if (!n.startsWith("get") && !n.startsWith("is") && !n.startsWith("set")
                    && !"hashCode".equals(n) && !"toString".equals(n) && !"equals".equals(n)) {
                fields.add(n);
            }
        }
        return fields;
    }

    /**
     * 查询
    */
    @Override
    public <T> LambdaQueryWrapper<T> query(Class<T> entityClass) {
        return new InMemQueryWrapper<>(entityClass);
    }

    /**
     * 更新
    */
    @Override
    public <T> LambdaUpdateWrapper<T> update(Class<T> entityClass) {
        return new InMemUpdateWrapper<>(entityClass);
    }

    /**
     * 删除
    */
    @Override
    public <T> LambdaDeleteWrapper<T> delete(Class<T> entityClass) {
        return new InMemDeleteWrapper<>(entityClass);
    }

    /**
     * 执行新查询
    */
    @Override
    protected <T> List<T> executeNewQuery(String where, Object[] args, Class<T> clazz, int limit, int offset) {
        throw new UnsupportedOperationException();
    }

    /**
     * 执行原生 选择：SQL 编译为 AST 后在表行引用上求值。
     *
     * <p>本引擎没有 {@code SqlExecutor}，原生语句能力完全由本方法提供，
     * 因此必须覆写接口规范入口 {@link Engine#querySql(String, Object...)}；
     * 执行前后由基类的 {@code interceptQuery} 统一回调 {@link EngineInterceptor}。</p>
     *
     * @param sql    选择 语句（支持 WHERE/订单 BY/限制/数量(*)）
     * @param params ? 绑定参数
     * @return 结果行
     */
    @Override
    public List<Map<String, Object>> querySql(String sql, Object... params) {
        // 空语句是调用方用法错误，必须给出可定位的 IllegalArgumentException；
        // 若直接进入 extractTable，Pattern.matcher(null) 会抛无消息的裸 NPE，
        // 调用方无法区分「用法错误」与「引擎内部缺陷」。
        if (sql == null) {
            throw new IllegalArgumentException("sql 不能为空");
        }
        Object[] args = params == null ? new Object[0] : params;
        String table = extractTable(sql);
        if (isBypassed(table)) {
            return fallback().querySql(sql, args);
        }
        touch(table);
        List<?> rows = dataStores.getOrDefault(table, Collections.emptyList());
        return interceptQuery(sql, args, () -> new MemorySqlParser().executeQuery(sql, rows, args));
    }

    /**
     * 执行原生查询并按行类型映射。
     *
     * <p>内存引擎没有 {@link SqlExecutor}，接口默认实现会按
     * {@code getExecutor() == null} 直接抛不支持异常 —— 但本引擎
     * {@link #supportsSql()} 为 true 且已具备完整语句通道，因此必须覆写本方法，
     * 否则能力声明与实际行为不一致。映射复用与
     * {@code InMemoryReactorEngine} 同一套 {@link MemorySqlLex.RowAccessor#toBean}。</p>
     *
     * @param ql      查询语句，不允许为 null
     * @param rowType 行类型，不允许为 null
     * @param params  绑定参数，可为 null（按无参处理）
     * @param <T>     行类型
     * @return 类型化结果列表
     * @throws IllegalArgumentException 语句或行类型为 null 时抛出
     */
    @Override
    public <T> List<T> querySql(String ql, Class<T> rowType, Object... params) {
        if (ql == null) {
            throw new IllegalArgumentException("ql 不能为空");
        }
        if (rowType == null) {
            throw new IllegalArgumentException("rowType 不能为空");
        }
        List<Map<String, Object>> rows = querySql(ql, params);
        List<T> out = Wraps.list(rows.size());
        for (Map<String, Object> row : rows) {
            out.add(MemorySqlLex.RowAccessor.toBean(row, rowType));
        }
        return out;
    }

    /**
     * 执行原生 DML：插入 / 更新 / 删除 直接作用于表行引用。
     *
     * <p>覆写接口规范入口 {@link Engine#executeSql(String, Object...)}，
     * 执行前后由基类的 {@code interceptUpdate} 统一回调 {@link EngineInterceptor}。</p>
     *
     * @param sql    DML 语句
     * @param params ? 绑定参数
     * @return 影响行数
     */
    @Override
    public int executeSql(String sql, Object... params) {
        Objects.requireNonNull(sql, "sql must not be null");
        Object[] args = params == null ? new Object[0] : params;
        return interceptUpdate(sql, args, () -> {
            var plan = new MemorySqlParser().parseDml(sql);
            if (plan instanceof InsertPlan ins) {
                // 只有 INSERT 会增加行数，才需要容量准入
                if (!admit(plan.table(), ins.rows().size(), false)) {
                    return fallback().executeSql(sql, args);
                }
            } else if (isBypassed(plan.table())) {
                // UPDATE / DELETE 不减到超限以下的问题不该由容量闸回答：
                // 事后收紧上限时若让释放行的语句也抛超限，调用方将无法自救
                return fallback().executeSql(sql, args);
            } else {
                touch(plan.table());
            }
            return mutate(plan.table(), () -> MemorySqlAst.executeDml(plan,
                    java.util.Arrays.asList(args),
                    () -> mutableRowsFor(plan.table())));
        });
    }

    /**
     * 是否支持原生语句执行
     * <p>内存引擎自带完整 SQL 解析与求值链路（{@link MemorySqlParser}），
     * 只是没有 JDBC 执行器，因此必须显式覆写返回 true，
     * 否则调用方会按 {@code getExecutor() == null} 误判为不支持 SQL。</p>
     *
     * @return 恒为 true
     */
    @Override
    public boolean supportsSql() {
        return true;
    }

    /**
     * 基于内存表执行更新：先摘除目标表索引，再委托基类内存更新。
     *
     * <p>基类 {@link AbstractEngine#executeUpdate} 走 {@code executeUpdateInMemory}，
     * 直接改写行对象字段，索引引用同时失效，因此必须随写失效，否则
     * {@link #tryIndexLookup} 仍按旧值命中行、查询结果与真实数据不一致。</p>
     */
    @Override
    public <T> int executeUpdate(UpdateSql<T> sql) {
        String table = getTableName(sql.entityClass());
        if (isBypassed(table)) {
            return fallbackStructured().executeUpdate(sql);
        }
        touch(table);
        return mutate(table, () -> super.executeUpdate(sql));
    }

    /**
     * 基于内存表执行删除：先摘除目标表索引，再委托基类内存删除。
     *
     * <p>基类删除会整体替换目标表行集合，索引指向旧集合引用，删除后成为悬空索引，
     * 必须随写失效，否则等值查询会命中已删除的行对象。</p>
     */
    @Override
    public <T> int executeDelete(DeleteSql<T> sql) {
        String table = getTableName(sql.entityClass());
        if (isBypassed(table)) {
            return fallbackStructured().executeDelete(sql);
        }
        touch(table);
        return mutate(table, () -> super.executeDelete(sql));
    }

    @Override
    public <T> int insert(Class<T> entityClass, T entity) {
        String table = getTableName(entityClass);
        if (!admit(table, 1L, false)) {
            return fallback().insert(entityClass, entity);
        }
        return mutate(table, () -> super.insert(entityClass, entity));
    }

    @Override
    public <T> int insertBatch(Class<T> entityClass, List<T> entities) {
        String table = getTableName(entityClass);
        long incoming = entities == null ? 0L : entities.size();
        if (!admit(table, incoming, false)) {
            return fallback().insertBatch(entityClass, entities);
        }
        return mutate(table, () -> super.insertBatch(entityClass, entities));
    }

    /**
     * 内存通道插入完成后的收尾钩子：新行进入表后，旧索引不包含它们，
     * 必须随写失效，否则新行的等值查询会漏命（索引未命中自动回退全表扫描）。
     *
     * @param entityClass 实体类类型
     * @param affected    本次插入行数
     */
    @Override
    protected void afterMemoryInsert(Class<?> entityClass, int affected) {
        invalidateIndexes(getTableName(entityClass));
    }

    /**
     * 获取指定表的可变行引用，表不存在时创建空表挂载。
     *
     * @param table 表名
     * @return 可变行引用列表
     */
    private List<Object> mutableRowsFor(String table) {
        dataStores.computeIfAbsent(table, k -> Wraps.list());
        @SuppressWarnings("unchecked")
        List<Object> rows = (List<Object>) dataStores.get(table);
        return rows;
    }

    /**
     * 提取 从 子句后的表名，供 选择 定位数据。
     *
     * @param sql 选择 语句
     * @return 表名
     * @throws IllegalArgumentException 缺少 从 子句时抛出
     */
    /**
     * 匹配 FROM 子句后表名的预编译正则；extractTable 位于查询热路径，
     * 预编译复用可避免每次调用重复 {@code Pattern.compile}。
     */
    private static final Pattern FROM_TABLE_PATTERN = Pattern.compile("(?i)FROM\\s+([\\w]+)");

    private static String extractTable(String sql) {
        Matcher m = FROM_TABLE_PATTERN.matcher(sql);
        if (!m.find()) {
            throw new IllegalArgumentException("缺少 FROM 子句: " + sql);
        }
        return m.group(1);
    }

    /**
     * evaluate查询。
     *
     * <p>旁路表的数据已交接给回落引擎，必须短路过去；不能把 wrapper 交回
     * {@link Engine#executeQuery(LambdaQueryWrapper)} 默认实现（它会回调
     * {@code wrapper.list()} 打回本引擎形成自调用）。</p>
     *
     * @param wrapper 方法入参 wrapper
     * @return 结果列表，无数据时为空列表
     */
    @SuppressWarnings("unchecked")
    <T> List<T> evaluateQuery(EngineQueryWrapper<T> wrapper) {
        String table = getTableName(wrapper.getEntityClass());
        if (isBypassed(table)) {
            return fallbackStructured().executeQuery(wrapper, wrapper.getEntityClass());
        }
        touch(table);
        List<T> data = getData(wrapper.getEntityClass());
        if (data.isEmpty()) {
            return data;
        }
        List<Condition> conditions = wrapper.getConditions();
        List<T> result;
        if (conditions.isEmpty()) {
            result = data;
        } else {
            List<T> candidates = tryIndexLookup(wrapper.getEntityClass(), conditions, data);
            if (candidates.isEmpty()) {
                return candidates;
            }
            Predicate<T> predicate = buildPredicate(wrapper.getEntityClass(), conditions);
            result = candidates.stream().filter(predicate).toList();
        }
        List<String> orderBys = wrapper.getOrderBys();
        if (!orderBys.isEmpty()) {
            result = Wraps.list(result);
            List<OrderKey> keys = compileOrderBys(wrapper.getEntityClass(), orderBys);
            if (!keys.isEmpty()) {
                result.sort((a, b) -> compareOrdered(a, b, keys));
            }
        }
        return result;
    }

    /**
     * 尝试索引lookup
     *
     * @param clazz clazz
     * @param conditions 条件
     * @param data 数据
     * @return 尝试索引lookup的结果
     */
    @SuppressWarnings("unchecked")
    private <T> List<T> tryIndexLookup(Class<T> clazz, List<Condition> conditions, List<T> data) {
        Condition first = conditions.getFirst();
        if (!"=".equals(first.getOperator()) || conditions.stream().anyMatch(c -> c.isNested()
                && "OR".equalsIgnoreCase(c.getNestedOperator()))) {
            return data;
        }
        String field = first.getColumnName();
        String tableName = getTableName(clazz);
        TableIndex tableIdx = indexes.get(tableName);
        if (tableIdx == null || tableIdx.rows() != data) {
            tableIdx = indexes.get("default");
        }
        if (tableIdx == null || tableIdx.rows() != data) {
            return data;
        }
        Map<Object, List<Object>> fieldIdx = tableIdx.fields().get(field);
        if (fieldIdx == null) {
            return data;
        }
        List<Object> matched = fieldIdx.getOrDefault(first.getValue() == null
                ? NULL_IDX_KEY : first.getValue(), Collections.emptyList());
        if (matched.isEmpty()) {
            return Collections.emptyList();
        }
        return (List<T>) matched;
    }

    /**
     * evaluate页。
     *
     * @param wrapper 方法入参 wrapper
     * @param pn 方法入参 pn
     * @param ps 方法入参 ps
     * @return 页 对象
     */
    <T> Page<T> evaluatePage(EngineQueryWrapper<T> wrapper, int pn, int ps) {
        String table = getTableName(wrapper.getEntityClass());
        // 旁路表交给回落引擎按它自己的分页能力取数（SQL 引擎可物理分页），
        // 用包装器重载而不是 wrapper.page()，避免回调回本引擎。
        if (isBypassed(table)) {
            return fallbackStructured().executePage(wrapper, wrapper.getEntityClass(), pn, ps);
        }
        // 有 ORDER BY 时保留「全量过滤 + 稳定排序 + 切片」：top-K 会让同键行的相对顺序
        // 与稳定排序不同，属可观测的结果变化，不在这条路径上做优化。
        if (!wrapper.getOrderBys().isEmpty()) {
            List<T> all = evaluateQuery(wrapper);
            int from = (pn - 1) * ps;
            int to = Math.min(from + ps, all.size());
            if (from >= all.size()) {
                return new Page<>(pn, ps, all.size(), Collections.emptyList());
            }
            // 独立副本，避免 subList 视图持有内存存储引用
            return new Page<>(pn, ps, all.size(), Wraps.list(all.subList(from, to)));
        }
        // 无 ORDER BY：总数单独计数、只收集目标页，不物化整表求值结果。
        touch(table);
        long total = countMatches(wrapper);
        if (pn <= 0 || ps <= 0) {
            return new Page<>(pn, ps, total, Collections.emptyList());
        }
        long from = (long) (pn - 1) * ps;
        if (from >= total) {
            return new Page<>(pn, ps, total, Collections.emptyList());
        }
        return new Page<>(pn, ps, total, pageSlice(wrapper, from, ps));
    }

    /**
     * 按顺序收集目标页的命中行（无 ORDER BY 路径）。
     *
     * @param wrapper 查询包装器
     * @param from    跳过前多少个命中行
     * @param ps      本页条数
     * @param <T>     行类型
     * @return 本页记录
     */
    private <T> List<T> pageSlice(EngineQueryWrapper<T> wrapper, long from, int ps) {
        List<Condition> conditions = wrapper.getConditions();
        List<T> candidates = candidatesOf(wrapper, conditions);
        Predicate<T> predicate = conditions.isEmpty()
                ? null : buildPredicate(wrapper.getEntityClass(), conditions);
        List<T> records = Wraps.list(ps);
        long matched = 0;
        for (T row : candidates) {
            if (predicate != null && !predicate.test(row)) {
                continue;
            }
            if (matched++ < from) {
                continue;
            }
            records.add(row);
            if (records.size() >= ps) {
                break;
            }
        }
        return records;
    }

    /**
     * 计数查询：只数命中行，不物化结果集合。
     *
     * <p>口径与 {@link #evaluateQuery(EngineQueryWrapper)} 完全一致（同一候选集与同一谓词），
     * 供 {@code wrapper.count()} 与缓存层复用——原先两者都靠 {@code list().size()}
     * 把整张结果表建出来只为取个长度。</p>
     *
     * @param wrapper 查询包装器
     * @param <T>     行类型
     * @return 命中行数
     */
    <T> long countQuery(EngineQueryWrapper<T> wrapper) {
        String table = getTableName(wrapper.getEntityClass());
        if (isBypassed(table)) {
            return fallbackStructured().queryCount(wrapper);
        }
        touch(table);
        return countMatches(wrapper);
    }

    /**
     * 统计命中行数（不物化结果）。
     *
     * @param wrapper 查询包装器
     * @param <T>     行类型
     * @return 命中行数
     */
    private <T> long countMatches(EngineQueryWrapper<T> wrapper) {
        List<Condition> conditions = wrapper.getConditions();
        List<T> candidates = candidatesOf(wrapper, conditions);
        if (candidates.isEmpty()) {
            return 0L;
        }
        if (conditions.isEmpty()) {
            return candidates.size();
        }
        Predicate<T> predicate = buildPredicate(wrapper.getEntityClass(), conditions);
        long count = 0;
        for (T row : candidates) {
            if (predicate.test(row)) {
                count++;
            }
        }
        return count;
    }

    /**
     * 取候选行：无条件下用整表，有条件时按等值二级索引收窄（不可用则回落整表）。
     *
     * @param wrapper    查询包装器
     * @param conditions 条件
     * @param <T>        行类型
     * @return 候选行
     */
    private <T> List<T> candidatesOf(EngineQueryWrapper<T> wrapper, List<Condition> conditions) {
        List<T> data = getData(wrapper.getEntityClass());
        if (data.isEmpty() || conditions.isEmpty()) {
            return data;
        }
        return tryIndexLookup(wrapper.getEntityClass(), conditions, data);
    }

    /**
     * evaluate更新。
     *
     * @param wrapper 方法入参 wrapper
     * @return 结果数值
     */
    <T> int evaluateUpdate(EngineUpdateWrapper<T> wrapper) {
        String table = getTableName(wrapper.getEntityClass());
        if (isBypassed(table)) {
            // 走 buildSql()：无 SET / 无 WHERE 的守卫由它自己校验，回落引擎只需执行语句
            return fallbackStructured().executeUpdate(wrapper.buildSql());
        }
        touch(table);
        return mutate(table, () -> evaluateUpdateRows(wrapper));
    }

    private <T> int evaluateUpdateRows(EngineUpdateWrapper<T> wrapper) {
        // 内存求值不经过 buildSql()，必须在此复用同一套全表守卫，
        // 否则无 WHERE 的 update() 会因空条件谓词恒真而更新整表（静默数据破坏）。
        wrapper.requireWhereCondition("更新");
        List<T> data = getData(wrapper.getEntityClass());
        if (data.isEmpty()) {
            return 0;
        }
        // 逐行改写字段，索引引用随之失效，先摘除目标表索引
        invalidateIndexes(getTableName(wrapper.getEntityClass()));
        Predicate<T> predicate = buildPredicate(wrapper.getEntityClass(), wrapper.getConditions());
        Map<String, Object> setValues = wrapper.getSetValues();
        if (setValues.isEmpty()) {
            return 0;
        }
        int count = 0;
        // 按下标就地改写并写回：文件映射存储的 get(i) 是反序列化副本，
        // 只改字段不写回就不会落盘；迭代时 set 会推进 modCount，必须用下标循环。
        for (int i = 0; i < data.size(); i++) {
            T item = data.get(i);
            if (predicate.test(item)) {
                for (Map.Entry<String, Object> e : setValues.entrySet()) {
                    MethodCache.setValue(item, e.getKey(), e.getValue());
                }
                data.set(i, item);
                count++;
            }
        }
        return count;
    }

    /**
     * evaluate删除。
     *
     * @param wrapper 方法入参 wrapper
     * @return 结果数值
     */
    <T> int evaluateDelete(EngineDeleteWrapper<T> wrapper) {
        String table = getTableName(wrapper.getEntityClass());
        if (isBypassed(table)) {
            return fallbackStructured().executeDelete(wrapper.buildSql());
        }
        touch(table);
        return mutate(table, () -> evaluateDeleteRows(wrapper));
    }

    private <T> int evaluateDeleteRows(EngineDeleteWrapper<T> wrapper) {
        // 与 evaluateUpdate 同理：空条件谓词取反后恒假，会删除整表。
        wrapper.requireWhereCondition("删除");
        List<T> data = getData(wrapper.getEntityClass());
        if (data.isEmpty()) {
            return 0;
        }
        // 删除会整体替换目标表行集合，索引指向旧集合引用，先摘除目标表索引
        invalidateIndexes(getTableName(wrapper.getEntityClass()));
        Predicate<T> predicate = buildPredicate(wrapper.getEntityClass(), wrapper.getConditions());
        int before = data.size();
        // 必须包成可变列表：toList() 产出不可变列表，替换进 dataStores 后，
        // 任何结构性写操作（executeSql DELETE 的 removeIf、内存通道 insert 的 add）都会抛 UOE。
        List<T> remaining = Wraps.list(data.stream().filter(predicate.negate()).toList());
        int removed = before - remaining.size();
        if (removed > 0) {
            for (Map.Entry<String, List<?>> entry : dataStores.entrySet()) {
                if (entry.getValue() == data) {
                    dataStores.put(entry.getKey(), remaining);
                }
            }
        }
        return removed;
    }

    @Override
    public void close() {
        synchronized (indexMutationLock) {
            indexes.clear();
        }
        synchronized (guardLock) {
            lastAccess.clear();
            bypassedTables.clear();
            rejectedWrites = 0L;
            evictedTables = 0L;
            expiredTables = 0L;
            bypassTransitions = 0L;
            restoredTables = 0L;
            restoredRows = 0L;
        }
        super.close();
    }

    /**
     * 构建Predicate
     *
     * @param clazz      行类型，用于一次解析全部字段取值句柄
     * @param conditions 条件
     * @return 构建predicate的结果
     */
    private static <T> Predicate<T> buildPredicate(Class<?> clazz, List<Condition> conditions) {
        if (conditions.isEmpty()) {
            return t -> true;
        }
        // 与 AbstractLambdaWrapper.buildWhere 的连接规则保持一致：
        // OR 嵌套分组与前文以 OR 连接，其余条件一律 AND。
        Predicate<T> result = toPredicate(clazz, conditions.getFirst());
        for (int i = 1; i < conditions.size(); i++) {
            Condition current = conditions.get(i);
            boolean leadingOr = current.isNested()
                    && "OR".equalsIgnoreCase(current.getNestedOperator());
            Predicate<T> next = toPredicate(clazz, current);
            result = leadingOr ? result.or(next) : result.and(next);
        }
        return result;
    }

    /**
     * 转为predicate
     *
     * @param clazz 行类型，用于一次解析字段取值句柄
     * @param c c
     * @return 转为predicate的结果
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static <T> Predicate<T> toPredicate(Class<?> clazz, Condition c) {
        // 嵌套条件（{@code and(Consumer)} / {@code or(Consumer)} 产生）没有 operator，
        // 必须先按 nestedOperator 折叠子条件，否则 switch(null) 抛 NPE。
        if (c.isNested()) {
            List<Condition> nested = c.getNested();
            if (CollectionUtils.isEmpty(nested)) {
                return t -> true;
            }
            boolean any = "OR".equalsIgnoreCase(c.getNestedOperator());
            Predicate<T> result = null;
            for (Condition child : nested) {
                Predicate<T> childPredicate = toPredicate(clazz, child);
                if (result == null) {
                    result = childPredicate;
                } else {
                    result = any ? result.or(childPredicate) : result.and(childPredicate);
                }
            }
            return result == null ? t -> true : result;
        }
        String field = c.getColumnName();
        String op = c.getOperator();
        Object val = c.getValue();
        // 取值句柄在条件构建期解析一次：热路径按行反射会为每行每条件付两次哈希查找
        MethodHandle getter = MethodCache.getterHandle(clazz, field);
        return switch (op) {
            case "=" -> t -> Objects.equals(read(t, getter, field), val);
            case "!=", "<>" -> t -> !Objects.equals(read(t, getter, field), val);
            // 字段或参数不可比较时不抛 ClassCastException，默认不命中
            case ">", ">=", "<", "<=" -> t -> {
                Object fieldVal = read(t, getter, field);
                Comparable fv = asComparable(fieldVal);
                if (fv == null) {
                    return false;
                }
                // 可比较：参数同类型，或可转换为目标类型
                Comparable cv = compareableOf(fv, val);
                if (cv == null) {
                    return false;
                }
                return switch (op) {
                    case ">" -> fv.compareTo(cv) > 0;
                    case ">=" -> fv.compareTo(cv) >= 0;
                    case "<" -> fv.compareTo(cv) < 0;
                    default -> fv.compareTo(cv) <= 0;
                };
            };
            case "LIKE" -> t -> like(read(t, getter, field), val);
            case "IS NULL" -> t -> read(t, getter, field) == null;
            case "IS NOT NULL" -> t -> read(t, getter, field) != null;
            case "IN" -> {
                // 集合常量在查询期固定：大集合转哈希，避免每行 O(|集合|) 线性查找
                Collection<?> values = val instanceof Collection<?> col ? lookupOf(col) : null;
                yield values == null
                        ? t -> false
                        : t -> values.contains(read(t, getter, field));
            }
            case "NOT IN" -> {
                Collection<?> values = val instanceof Collection<?> col ? lookupOf(col) : null;
                yield values == null
                        ? t -> true
                        : t -> !values.contains(read(t, getter, field));
            }
            case "BETWEEN" -> {
                Object[] range = val instanceof Object[] arr ? arr : null;
                if (range == null || range.length < 2) {
                    yield t -> false;
                }
                yield t -> {
                    Object fieldVal = read(t, getter, field);
                    Comparable fv = asComparable(fieldVal);
                    if (fv == null) {
                        return false;
                    }
                    // 上下界需转为字段类型才可比较，转换失败则不匹配
                    Comparable start = compareableOf(fv, range[0]);
                    Comparable end = compareableOf(fv, range[1]);
                    if (start == null || end == null) {
                        return false;
                    }
                    return fv.compareTo(start) >= 0 && fv.compareTo(end) <= 0;
                };
            }
            default -> t -> true;
        };
    }

    /**
     * 按预解析句柄读取字段值，句柄缺失或调用失败时回退到按字段名反射。
     *
     * @param row    行对象
     * @param getter 预解析的取值句柄，可为 {@code null}
     * @param field  字段名，回退路径使用
     * @return 字段值
     */
    private static Object read(Object row, MethodHandle getter, String field) {
        if (getter != null) {
            try {
                return getter.invoke(row);
            } catch (Throwable ignored) {
                // 句柄调用失败（跨模块访问受限等），降级到按字段名反射
            }
        }
        return MethodCache.getValue(row, field);
    }

    /**
     * 集合常量转查找结构：已是 {@link Set} 或规模很小时原样使用，否则复制成哈希表。
     *
     * @param values 集合常量
     * @return 可做 O(1) 成员判定的集合
     */
    private static Collection<?> lookupOf(Collection<?> values) {
        if (values instanceof Set<?> || values.size() < IN_SET_THRESHOLD) {
            return values;
        }
        return new HashSet<Object>(values);
    }

    /**
     * 转为 Comparable，取不到（null 或非 Comparable）时返回 null，避免 ClassCastException。
     */
    private static Comparable asComparable(Object value) {
        if (value == null || !(value instanceof Comparable c)) {
            return null;
        }
        return c;
    }

    /**
     * 尝试将参数转到字段类型后再比较，失败时返回 null。
     *
     * @param fieldVal 字段值
     * @param paramVal 参数值
     * @return 转换后的 Comparable，无法比较时返回 null
     */
    private static Comparable compareableOf(Object fieldVal, Object paramVal) {
        if (paramVal == null) {
            return null;
        }
        Object cv = convertToMatch(fieldVal, paramVal);
        if (cv == null || !fieldVal.getClass().isInstance(cv)) {
            return null;
        }
        return (Comparable) cv;
    }

    /**
     * Like
     *
     * @param fieldVal 字段val
     * @param patternVal 模式val
     * @return like的结果
     */
    private static boolean like(Object fieldVal, Object patternVal) {
        if (fieldVal == null || patternVal == null) {
            return false;
        }
        return MemorySqlLex.like(String.valueOf(fieldVal), String.valueOf(patternVal));
    }

    /**
     * 转换转为匹配
     *
     * @param fieldValue 字段值
     * @param paramValue 参数值
     * @return 转换转为匹配的结果
     */
    private static Object convertToMatch(Object fieldValue, Object paramValue) {
        if (fieldValue == null || paramValue == null) {
            return paramValue;
        }
        if (fieldValue.getClass().isInstance(paramValue)) {
            return paramValue;
        }
        if (fieldValue instanceof Number) {
            try {
                String s = String.valueOf(paramValue).trim();
                if (fieldValue instanceof Integer) {
                    return Integer.valueOf(s);
                }
                if (fieldValue instanceof Long) {
                    return Long.valueOf(s);
                }
                if (fieldValue instanceof Double) {
                    return Double.valueOf(s);
                }
                if (fieldValue instanceof Float) {
                    return Float.valueOf(s);
                }
                if (fieldValue instanceof Short) {
                    return Short.valueOf(s);
                }
                if (fieldValue instanceof Byte) {
                    return Byte.valueOf(s);
                }
            } catch (NumberFormatException e) {
                log.debug("[datasource] 参数值数值转换失败，回退后续分支: {}", e.getMessage());
            }
        }
        if (fieldValue instanceof String) {
            return String.valueOf(paramValue);
        }
        return paramValue;
    }

    /**
     * 比较订单
     *
     * @param a a
     * @param b b
     * @param keys 预编译排序项
     * @return compare订单的结果
     * @author CH
     * @since 4.0.0
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static <T> int compareOrdered(T a, T b, List<OrderKey> keys) {
        for (OrderKey key : keys) {
            Object va = read(a, key.getter(), key.field());
            Object vb = read(b, key.getter(), key.field());
            int cmp;
            if (va == null && vb == null) {
                cmp = 0;
            } else if (va == null) {
                cmp = -1;
            } else if (vb == null) {
                cmp = 1;
            } else if (va instanceof Comparable c1 && vb instanceof Comparable c2) {
                cmp = c1.compareTo(c2);
            } else {
                cmp = va.toString().compareTo(vb.toString());
            }
            if (cmp != 0) {
                return key.desc() ? -cmp : cmp;
            }
        }
        return 0;
    }

    /**
     * 预编译排序项。
     *
     * <p>原实现把 {@code split("\\s+")} 与字段名查找放在比较器里，N log N 次比较
     * 每次都要重新解析方向并做两次哈希查找；这里在查询期解析一次。</p>
     *
     * @param clazz    行类型
     * @param orderBys ORDER BY 片段（{@code 字段 [ASC|DESC]}）
     * @return 预编译排序项，空片段被忽略
     */
    private static List<OrderKey> compileOrderBys(Class<?> clazz, List<String> orderBys) {
        List<OrderKey> keys = Wraps.list(orderBys.size());
        for (String ob : orderBys) {
            if (ob == null) {
                continue;
            }
            String[] parts = ob.trim().split("\\s+");
            if (parts.length == 0 || parts[0].isEmpty()) {
                continue;
            }
            keys.add(new OrderKey(parts[0], parts.length > 1 && "DESC".equalsIgnoreCase(parts[1]),
                    MethodCache.getterHandle(clazz, parts[0])));
        }
        return keys;
    }

    private class InMemQueryWrapper<T> extends EngineQueryWrapper<T> {
        /**
         * In Mem Query Wrapper
         * @param clazz 参数
         * @return 返回值
        */
        InMemQueryWrapper(Class<T> clazz) {
            super(InMemoryEngine.this, clazz);
        }

        /**
         * 列表
        */
        @Override
        public List<T> list() {
            return evaluateQuery(this);
        }

        /**
         * One
        */
        @Override
        public T one() {
            List<T> list = list();
            return list.isEmpty() ? null : list.getFirst();
        }

        /**
         * Page
         *
         * @param pn pn
         * @param ps ps
         * @return page的结果
         * @author CH
         * @since 4.0.0
         */
        @Override
        public Page<T> page(int pn, int ps) {
            return evaluatePage(this, pn, ps);
        }

        /**
         * Count
         * <p>内存引擎无物理 COUNT 可下推，走只计数不物化结果的同语义通道
         * （{@link InMemoryEngine#countQuery}），与 {@code list()} / {@code page()} 保持同一套过滤语义。</p>
         *
         * @return 命中行数
         */
        @Override
        public long count() {
            return countQuery(this);
        }
    }

    private class InMemUpdateWrapper<T> extends EngineUpdateWrapper<T> {
        /**
         * In Mem Update Wrapper
         * @param clazz 参数
         * @return 返回值
        */
        InMemUpdateWrapper(Class<T> clazz) {
            super(InMemoryEngine.this, clazz);
        }

        /**
         * 更新
         *
         * @return 更新的结果
         * @author CH
         * @since 4.0.0
         */
        @Override
        public int update() {
            return evaluateUpdate(this);
        }
    }

    private class InMemDeleteWrapper<T> extends EngineDeleteWrapper<T> {
        /**
         * In Mem Delete Wrapper
         * @param clazz 参数
         * @return 返回值
        */
        InMemDeleteWrapper(Class<T> clazz) {
            super(InMemoryEngine.this, clazz);
        }

        /**
         * 移除
        */
        @Override
        public int remove() {
            return evaluateDelete(this);
        }
    }
}
