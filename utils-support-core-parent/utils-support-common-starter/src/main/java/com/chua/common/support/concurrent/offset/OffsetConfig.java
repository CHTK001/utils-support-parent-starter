package com.chua.common.support.concurrent.offset;

import java.nio.file.Path;
import lombok.ToString;

/**
 * offset 配置。
 *
 * @author CH
 * @since 4.0.0.43
 */
@ToString
public class OffsetConfig {

    /**
     * 是否持久化到文件
     */
    private boolean persistent = true;

    /**
     * 索引（位点）根目录系统属性：{@code datalake.offset.base-path}。
     * 未设置时回落临时目录下的 {@code datalake/offset}，与历史行为一致。
     */
    public static final String BASE_PATH_PROPERTY = "datalake.offset.base-path";

    /**
     * 文件存储根目录
     */
    private Path basePath = defaultBasePath();

    /**
     * 字节缓存刷新间隔（毫秒）
     */
    private long flushInterval = 5000L;

    /**
     * SPI provider 名称，默认 "file"
     */
    private String provider = "file";

    /**
     * 构造方法，创建 偏移量配置 实例。
     * @return 返回值
    */
    OffsetConfig() {
    }

    /**
     * 构造方法，创建 偏移量配置 实例。
     * @param basePath base路径，不允许为 null
     * @param persistent persistent（布尔开关）
     * @return 返回值
    */
    OffsetConfig(Path basePath, boolean persistent) {
        this.basePath = basePath;
        this.persistent = persistent;
    }

    /**
     * 获取BasePath
     * @return 路径 对象
     */
    public Path getBasePath() {
        return basePath;
    }

    /**
     * 是否Persistent
     * @return 是否成功（true 表示成功）
     */
    public boolean isPersistent() {
        return persistent;
    }

    /**
     * 获取刷新Interval
     * @return 结果数值
     */
    public long getFlushInterval() {
        return flushInterval;
    }

    /**
     * 获取Provider
     * @return 结果字符串
     */
    public String getProvider() {
        return provider;
    }

    /**
     * 设置文件存储根目录
     *
     * @param basePath 根目录
     * @return this
     */
    public OffsetConfig setBasePath(Path basePath) {
        this.basePath = basePath;
        return this;
    }

    /**
     * 设置是否持久化
     *
     * @param persistent 持久化标志
     * @return this
     */
    public OffsetConfig setPersistent(boolean persistent) {
        this.persistent = persistent;
        return this;
    }

    /**
     * 设置刷新间隔（毫秒）
     *
     * @param flushInterval 刷新间隔
     * @return this
     */
    public OffsetConfig setFlushInterval(long flushInterval) {
        this.flushInterval = flushInterval;
        return this;
    }

    /**
     * 设置 SPI provider 名称
     *
     * @param provider provider 名
     * @return this
     */
    public OffsetConfig setProvider(String provider) {
        this.provider = provider;
        return this;
    }

    /**
     * 创建默认配置。
     *
     * @return 默认配置
     */
    public static OffsetConfig createDefault() {
        return new OffsetConfig();
    }

    /**
     * 解析索引根目录：系统属性 {@value #BASE_PATH_PROPERTY} 优先，其次临时目录。
     *
     * @return 索引根目录
     */
    public static Path defaultBasePath() {
        String configured = System.getProperty(BASE_PATH_PROPERTY);
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured.trim());
        }
        return Path.of(System.getProperty("java.io.tmpdir", "/tmp"), "datalake", "offset");
    }
}
