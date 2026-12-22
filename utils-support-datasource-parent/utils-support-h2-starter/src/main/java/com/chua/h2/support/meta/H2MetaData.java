package com.chua.h2.support.meta;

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
 * H2 元数据入口，提供对象化 DDL（建表/删表/重命名）。
 *
 * <p>通过 SPI 注册，H2Engine.meta() 自动加载。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
public class H2MetaData extends AbstractMetaData {

    /**
     * 构造方法。
     *
     * @param engine 引擎实例
     */
    public H2MetaData(Engine engine) {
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
     * H2 支持索引管理（标准 {@code CREATE INDEX} / {@code DROP INDEX}）。
     *
     * @return 恒为 true
     */
    @Override
    public boolean supportsIndex() {
        return true;
    }

    /**
     * H2 支持外键管理（{@code getImportedKeys} 读 + {@code ALTER TABLE ... ADD/DROP CONSTRAINT} 写）。
     *
     * @return 恒为 true
     */
    @Override
    public boolean supportsForeignKey() {
        return true;
    }

    /**
     * H2 支持检索索引入口，但这是<b>降级实现</b>：H2 2.x 移除了内置全文检索，
     * {@code search().create(...)} 实际建的是普通二级索引，关键字查询要靠 {@code LIKE}。
     * 返回 true 只表示 {@link #search()} 入口可用、能建/读/删索引；
     * 分词、相关性打分、分片副本等全文语义不支持（构建器会汇总告警而不是静默丢弃）。
     *
     * @return 恒为 true
     */
    @Override
    public boolean supportsSearch() {
        return true;
    }

    @Override
    public MetaTrigger trigger() {
        throw new UnsupportedOperationException("H2 暂不支持触发器元数据操作");
    }

    @Override
    public MetaTrigger trigger(String triggerName) {
        throw new UnsupportedOperationException("H2 暂不支持触发器元数据操作");
    }

    @Override
    public MetaProcedure procedure() {
        throw new UnsupportedOperationException("H2 暂不支持存储过程元数据操作");
    }

    @Override
    public MetaProcedure procedure(String procedureName) {
        throw new UnsupportedOperationException("H2 暂不支持存储过程元数据操作");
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
        return new H2MetaSearch(this, engine);
    }

    @Override
    public MetaSearch search(String indexName) {
        return new H2MetaSearch(this, engine);
    }

    @Override
    public MetaUser user() {
        throw new UnsupportedOperationException("H2 暂不支持用户元数据操作");
    }

    @Override
    public MetaPermission permission() {
        throw new UnsupportedOperationException("H2 暂不支持权限元数据操作");
    }
}
