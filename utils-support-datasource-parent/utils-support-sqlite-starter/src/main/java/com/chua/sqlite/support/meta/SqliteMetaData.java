package com.chua.sqlite.support.meta;

import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.meta.MetaForeignKey;
import com.chua.common.support.lang.datasource.meta.MetaIndex;
import com.chua.common.support.lang.datasource.meta.MetaPermission;
import com.chua.common.support.lang.datasource.meta.MetaProcedure;
import com.chua.common.support.lang.datasource.meta.MetaSearch;
import com.chua.common.support.lang.datasource.meta.MetaTable;
import com.chua.common.support.lang.datasource.meta.MetaTrigger;
import com.chua.common.support.lang.datasource.meta.MetaUser;
import com.chua.common.support.lang.datasource.meta.MetaView;
import com.chua.datasource.support.meta.AbstractMetaData;
import com.chua.datasource.support.meta.JdbcMetaForeignKey;
import com.chua.datasource.support.meta.JdbcMetaIndex;
import com.chua.datasource.support.meta.JdbcMetaTable;
import com.chua.datasource.support.meta.JdbcMetaView;

/**
 * sqlite 元数据入口，提供对象化 DDL（建表/删表/重命名）。
 *
 * <p>通过 SPI 注册，SqliteEngine.meta() 自动加载。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
public class SqliteMetaData extends AbstractMetaData {

    /**
     * 构造方法。
     *
     * @param engine 引擎实例
     */
    public SqliteMetaData(Engine engine) {
        super(engine);
    }

    @Override
    public MetaTable table() {
        return new JdbcMetaTable(this, engine);
    }

    @Override
    public MetaTable table(String tableName) {
        return new JdbcMetaTable(this, engine, tableName);
    }

    @Override
    public MetaView view() {
        return new JdbcMetaView(this, engine);
    }

    @Override
    public MetaView view(String viewName) {
        return new JdbcMetaView(this, engine, viewName);
    }

    @Override
    public MetaIndex index() {
        return new JdbcMetaIndex(this, engine);
    }

    @Override
    public MetaIndex index(String indexName) {
        return new JdbcMetaIndex(this, engine, indexName);
    }

    /**
     * SQLite 支持索引管理（标准 {@code CREATE INDEX} / {@code DROP INDEX}）。
     *
     * @return 恒为 true
     */
    @Override
    public boolean supportsIndex() {
        return true;
    }

    /**
     * SQLite 支持外键<b>读</b>（{@code getImportedKeys}），写能力不受支持。
     *
     * <p><b>2026-12-21 真实实例实测</b>：SQLite 的外键只能在 {@code CREATE TABLE} 时内联声明，
     * <strong>既不支持</strong> {@code ALTER TABLE ... ADD CONSTRAINT}，也<strong>不支持</strong>
     * {@code ALTER TABLE ... DROP CONSTRAINT}（要重建整表）。因此 {@code fk().add(...)}
     * 与 {@code drop(...)} 都会在发语句前显式抛 {@link UnsupportedOperationException}
     * 并说明「建表时声明 / 重建表」。</p>
     *
     * <p>能力位返回 true 表示 {@link #fk()} 入口可用（读路径已验证：内联声明外键后
     * {@code list()} 能读回名字、引用表、引用列与 {@code ON DELETE} 规则）。</p>
     *
     * @return 恒为 true
     */
    @Override
    public boolean supportsForeignKey() {
        return true;
    }

    /**
     * SQLite 支持检索索引管理，且是<b>真实全文检索</b>：底层经 FTS5 虚拟表管理索引
     * （{@code create} 建虚表、{@code optimize} 发 {@code insert into ... values('optimize')}
     * 做段落合并），不是普通索引的代称。
     *
     * <p>能力边界：FTS5 只能落在单个 sqlite 文件内（无分片副本）、虚表列一律按文本索引
     * （没有字段映射层），这些由构建器显式拒绝或告警，不静默丢弃。</p>
     *
     * @return 恒为 true
     */
    @Override
    public boolean supportsSearch() {
        return true;
    }

    @Override
    public MetaTrigger trigger() {
        throw new UnsupportedOperationException("SQLite 暂不支持触发器元数据操作");
    }

    @Override
    public MetaTrigger trigger(String triggerName) {
        throw new UnsupportedOperationException("SQLite 暂不支持触发器元数据操作");
    }

    @Override
    public MetaProcedure procedure() {
        throw new UnsupportedOperationException("SQLite 暂不支持存储过程元数据操作");
    }

    @Override
    public MetaProcedure procedure(String procedureName) {
        throw new UnsupportedOperationException("SQLite 暂不支持存储过程元数据操作");
    }

    @Override
    public MetaForeignKey fk() {
        return new JdbcMetaForeignKey(this, engine);
    }

    @Override
    public MetaForeignKey fk(String fkName) {
        return new JdbcMetaForeignKey(this, engine, fkName, true);
    }

    @Override
    public MetaSearch search() {
        return new SqliteMetaSearch(this, engine);
    }

    @Override
    public MetaSearch search(String indexName) {
        return new SqliteMetaSearch(this, engine);
    }

    @Override
    public MetaUser user() {
        throw new UnsupportedOperationException("SQLite 暂不支持用户元数据操作");
    }

    @Override
    public MetaPermission permission() {
        throw new UnsupportedOperationException("SQLite 暂不支持权限元数据操作");
    }
}
