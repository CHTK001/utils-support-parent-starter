package com.chua.duckdb.support.meta;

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
 * duckdb 元数据入口，提供对象化 DDL（建表/删表/重命名）。
 *
 * <p>通过 SPI 注册，DuckDBEngine.meta() 自动加载。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
public class DuckdbMetaData extends AbstractMetaData {

    /**
     * 构造方法。
     *
     * @param engine 引擎实例
     */
    public DuckdbMetaData(Engine engine) {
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
     * DuckDB 支持索引管理（标准 {@code CREATE INDEX} / {@code DROP INDEX}）。
     *
     * @return 恒为 true
     */
    @Override
    public boolean supportsIndex() {
        return true;
    }

    /**
     * DuckDB 支持外键<b>读</b>（{@code getImportedKeys}）。
     *
     * <p><b>写能力受限（2026-12-21 真实实例实测）</b>：DuckDB 只支持在
     * {@code CREATE TABLE} 时内联声明外键，<strong>不支持</strong>
     * {@code ALTER TABLE ... ADD/DROP CONSTRAINT}。因此 {@code fk().add(...)}
     * 与 {@code drop(...)} 在该库上会显式抛 {@link UnsupportedOperationException}
     * 并说明「要建表时声明」，不发出必然失败的 SQL。</p>
     *
     * <p>另注：DuckDB 不保留 {@code CREATE TABLE} 里 {@code CONSTRAINT} 的自定义名，
     * 会自己生成 {@code <表>_<列>_<列>_fkey}，因此按名字查询要用读回来的实际名。</p>
     *
     * <p>能力位返回 true 表示 {@link #fk()} 入口可用（读路径已验证）。</p>
     *
     * @return 恒为 true
     */
    @Override
    public boolean supportsForeignKey() {
        return true;
    }

    @Override
    public MetaTrigger trigger() {
        throw new UnsupportedOperationException("DuckDB 暂不支持触发器元数据操作");
    }

    @Override
    public MetaTrigger trigger(String triggerName) {
        throw new UnsupportedOperationException("DuckDB 暂不支持触发器元数据操作");
    }

    @Override
    public MetaProcedure procedure() {
        throw new UnsupportedOperationException("DuckDB 暂不支持存储过程元数据操作");
    }

    @Override
    public MetaProcedure procedure(String procedureName) {
        throw new UnsupportedOperationException("DuckDB 暂不支持存储过程元数据操作");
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
        throw new UnsupportedOperationException("DuckDB 暂不支持搜索引擎索引操作");
    }

    @Override
    public MetaSearch search(String indexName) {
        throw new UnsupportedOperationException("DuckDB 暂不支持搜索引擎索引操作");
    }

    @Override
    public MetaUser user() {
        throw new UnsupportedOperationException("DuckDB 暂不支持用户元数据操作");
    }

    @Override
    public MetaPermission permission() {
        throw new UnsupportedOperationException("DuckDB 暂不支持权限元数据操作");
    }
}
