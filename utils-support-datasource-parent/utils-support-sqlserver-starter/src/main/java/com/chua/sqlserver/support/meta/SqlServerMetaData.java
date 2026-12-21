package com.chua.sqlserver.support.meta;

import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.meta.MetaForeignKey;
import com.chua.common.support.lang.datasource.meta.MetaPermission;
import com.chua.common.support.lang.datasource.meta.MetaProcedure;
import com.chua.common.support.lang.datasource.meta.MetaSearch;
import com.chua.common.support.lang.datasource.meta.MetaTrigger;
import com.chua.common.support.lang.datasource.meta.MetaUser;
import com.chua.datasource.support.meta.AbstractMetaData;
import com.chua.datasource.support.meta.JdbcMetaIndex;
import com.chua.datasource.support.meta.JdbcMetaTable;
import com.chua.datasource.support.meta.JdbcMetaView;
import com.chua.common.support.lang.datasource.meta.MetaIndex;
import com.chua.common.support.lang.datasource.meta.MetaTable;
import com.chua.common.support.lang.datasource.meta.MetaView;

/**
 * SQL Server 元数据入口。
 *
 * <p><b>为什么新建</b>：SQL Server 此前没有 {@code MetaData} SPI 实现，
 * {@code engine.meta()} 落到 {@code DefaultMetaData}，建表/建索引/建视图全部不可用——
 * 这是能力缺口，不是产品不支持（SQL Server 明明有完整 DDL）。</p>
 *
 * <p><b>本轮只接已确认可移植的三项</b>：表（{@link JdbcMetaTable}）、视图
 * （{@link JdbcMetaView}）、索引（{@link JdbcMetaIndex}），三者都走标准 JDBC 元数据与
 * 标准 DDL。触发器 / 存储过程 / 外键 / 用户 / 权限 / 搜索索引仍显式不支持，
 * 能力位如实返回 {@code false}——不虚报。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public class SqlServerMetaData extends AbstractMetaData {

    /**
     * 构造元数据入口。
     *
     * @param engine 引擎实例
     */
    public SqlServerMetaData(Engine engine) {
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
     * 索引走通用实现，能力位为 true。
     *
     * @return 恒为 true
     */
    @Override
    public boolean supportsIndex() {
        return true;
    }

    @Override
    public MetaTrigger trigger() {
        throw new UnsupportedOperationException("SQL Server 触发器元数据尚未实现");
    }

    @Override
    public MetaTrigger trigger(String triggerName) {
        throw new UnsupportedOperationException("SQL Server 触发器元数据尚未实现");
    }

    @Override
    public MetaProcedure procedure() {
        throw new UnsupportedOperationException("SQL Server 存储过程元数据尚未实现");
    }

    @Override
    public MetaProcedure procedure(String procedureName) {
        throw new UnsupportedOperationException("SQL Server 存储过程元数据尚未实现");
    }

    @Override
    public MetaForeignKey fk() {
        throw new UnsupportedOperationException("SQL Server 外键元数据尚未实现");
    }

    @Override
    public MetaForeignKey fk(String fkName) {
        throw new UnsupportedOperationException("SQL Server 外键元数据尚未实现");
    }

    @Override
    public MetaUser user() {
        throw new UnsupportedOperationException("SQL Server 用户元数据尚未实现");
    }

    @Override
    public MetaPermission permission() {
        throw new UnsupportedOperationException("SQL Server 权限元数据尚未实现");
    }

    @Override
    public MetaSearch search() {
        throw new UnsupportedOperationException("SQL Server 没有独立的搜索索引对象");
    }

    @Override
    public MetaSearch search(String indexName) {
        throw new UnsupportedOperationException("SQL Server 没有独立的搜索索引对象");
    }
}
