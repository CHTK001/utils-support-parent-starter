package com.chua.common.support.lang.datasource.meta;

/**
 * 空元数据实现：所有入口一律抛出 {@link UnsupportedOperationException}。
 *
 * <p><b>为什么需要</b>：{@code Engine#metadata()} 是契约级入口，必须返回非 null，
 * 否则调用方每次都要判空再判异常。本类提供一个「明确说不可用」的实现，
 * 让能力探测（{@code supportsUser()} 等）与调用方失败原因保持同一来源。</p>
 *
 * <p><b>与 {@code DefaultMetaData} 的分工</b>：{@code DefaultMetaData} 在
 * datasource 模块，由 {@code AbstractEngine#meta()} 返回，可按子类覆盖；
 * 本类在 common 模块，供 {@code Engine} 契约的默认方法使用，不依赖任何上层类型
 * （common 被 datasource 依赖，反向引用会形成 Maven 环）。</p>
 *
 * <p><b>错误文案</b>：每条都带上能力名，调用方无需翻代码即可定位缺口。
 * 文案刻意不含引擎类名——具体引擎名由调用方在捕获后自行补充。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public final class EmptyMetaData implements MetaData {

    /**
     * 共享实例：无状态，可安全复用。
     */
    public static final EmptyMetaData INSTANCE = new EmptyMetaData();

    private EmptyMetaData() {
    }

    @Override
    public MetaTable table() {
        throw unsupported("表");
    }

    @Override
    public MetaTable table(String tableName) {
        throw unsupported("表");
    }

    @Override
    public MetaView view() {
        throw unsupported("视图");
    }

    @Override
    public MetaView view(String viewName) {
        throw unsupported("视图");
    }

    @Override
    public MetaIndex index() {
        throw unsupported("索引");
    }

    @Override
    public MetaIndex index(String indexName) {
        throw unsupported("索引");
    }

    @Override
    public MetaTrigger trigger() {
        throw unsupported("触发器");
    }

    @Override
    public MetaTrigger trigger(String triggerName) {
        throw unsupported("触发器");
    }

    @Override
    public MetaProcedure procedure() {
        throw unsupported("存储过程");
    }

    @Override
    public MetaProcedure procedure(String procedureName) {
        throw unsupported("存储过程");
    }

    @Override
    public MetaForeignKey fk() {
        throw unsupported("外键");
    }

    @Override
    public MetaForeignKey fk(String fkName) {
        throw unsupported("外键");
    }

    @Override
    public MetaUser user() {
        throw unsupported("用户");
    }

    @Override
    public MetaPermission permission() {
        throw unsupported("权限");
    }

    @Override
    public MetaSearch search() {
        throw unsupported("搜索索引");
    }

    @Override
    public MetaSearch search(String indexName) {
        throw unsupported("搜索索引");
    }

    /**
     * 构造统一的「能力未实现」异常。
     *
     * @param capability 能力名（如「索引」）
     * @return 待抛出的异常
     */
    private static UnsupportedOperationException unsupported(String capability) {
        return new UnsupportedOperationException("当前引擎未提供" + capability + "元数据能力");
    }
}
