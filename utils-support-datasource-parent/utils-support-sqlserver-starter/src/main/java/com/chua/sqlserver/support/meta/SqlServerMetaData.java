package com.chua.sqlserver.support.meta;

import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.meta.MetaForeignKey;
import com.chua.common.support.lang.datasource.meta.MetaPermission;
import com.chua.common.support.lang.datasource.meta.MetaProcedure;
import com.chua.common.support.lang.datasource.meta.MetaSearch;
import com.chua.common.support.lang.datasource.meta.MetaTrigger;
import com.chua.common.support.lang.datasource.meta.MetaUser;
import com.chua.datasource.support.meta.AbstractMetaData;
import com.chua.datasource.support.meta.JdbcMetaForeignKey;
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
 * <p><b>已接能力</b>：表（{@link JdbcMetaTable}）、视图（{@link JdbcMetaView}）、
 * 索引（{@link JdbcMetaIndex}）、外键（{@link JdbcMetaForeignKey}）走通用 JDBC 实现；
 * 用户（{@link SqlServerMetaUser}）、存储过程（{@link SqlServerMetaProcedure}）、
 * 权限（{@link SqlServerMetaPermission}）、触发器（{@link SqlServerMetaTrigger}）为
 * SQL Server 方言实现。搜索索引仍显式不支持，能力位如实返回 {@code false}——不虚报。</p>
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
        return new SqlServerMetaTrigger(this, engine);
    }

    @Override
    public MetaTrigger trigger(String triggerName) {
        return new SqlServerMetaTrigger(this, engine, triggerName);
    }

    /**
     * SQL Server 支持触发器管理（{@code sys.triggers} + {@code CREATE/DROP/ENABLE/DISABLE TRIGGER}）。
     *
     * <p>只有 AFTER、语句级触发；BEFORE / {@code FOR EACH ROW} / 注释子句显式拒绝。</p>
     *
     * @return 恒为 true
     */
    @Override
    public boolean supportsTrigger() {
        return true;
    }

    @Override
    public MetaProcedure procedure() {
        return new SqlServerMetaProcedure(this, engine);
    }

    @Override
    public MetaProcedure procedure(String procedureName) {
        return new SqlServerMetaProcedure(this, engine, procedureName);
    }

    /**
     * SQL Server 支持存储过程管理（{@code sys.procedures} + {@code CREATE/DROP PROCEDURE}）。
     *
     * @return 恒为 true
     */
    @Override
    public boolean supportsProcedure() {
        return true;
    }

    @Override
    public MetaForeignKey fk() {
        return new JdbcMetaForeignKey(this, engine);
    }

    @Override
    public MetaForeignKey fk(String fkName) {
        return new JdbcMetaForeignKey(this, engine, fkName, true);
    }

    /**
     * SQL Server 支持外键管理（{@code getImportedKeys} + {@code ALTER TABLE ... ADD/DROP CONSTRAINT}）。
     *
     * @return 恒为 true
     */
    @Override
    public boolean supportsForeignKey() {
        return true;
    }

    @Override
    public MetaUser user() {
        return new SqlServerMetaUser(this);
    }

    /**
     * SQL Server 支持用户管理（数据库用户 + 关联登录名）。
     *
     * @return 恒为 true
     */
    @Override
    public boolean supportsUser() {
        return true;
    }

    @Override
    public MetaPermission permission() {
        return new SqlServerMetaPermission(this);
    }

    /**
     * SQL Server 支持权限管理（{@code sys.database_permissions} + {@code GRANT/REVOKE}）。
     *
     * @return 恒为 true
     */
    @Override
    public boolean supportsPermission() {
        return true;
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
