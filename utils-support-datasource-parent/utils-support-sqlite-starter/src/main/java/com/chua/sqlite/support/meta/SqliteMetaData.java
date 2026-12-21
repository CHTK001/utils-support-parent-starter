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
     * SQLite 支持外键读（{@code getImportedKeys}），写能力不对称：能 {@code ADD CONSTRAINT}，
     * 但<strong>不能</strong> {@code DROP CONSTRAINT}（SQLite 必须重建整表）。
     *
     * <p>能力位这里返回 true，只表示 {@link #fk()} 入口可用；{@code drop(...)} 在
     * SQLite 上会显式抛 {@link UnsupportedOperationException} 并说明原因，
     * 不生成一条必然失败的 SQL。</p>
     *
     * @return 恒为 true
     */
    @Override
    public boolean supportsForeignKey() {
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
