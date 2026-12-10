package com.chua.geoip2.support;

import com.chua.common.support.network.ip.GeoCity;
import com.chua.common.support.network.ip.GeoSetting;
import com.chua.common.support.network.ip.IpLocation;
import com.chua.common.support.network.ip.IpPosition;
import com.chua.common.support.spi.annotations.Spi;
import com.maxmind.geoip2.DatabaseReader;
import com.maxmind.geoip2.model.CityResponse;
import com.maxmind.geoip2.record.City;
import com.maxmind.geoip2.record.Country;
import com.maxmind.geoip2.record.Subdivision;
import lombok.extern.slf4j.Slf4j;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Path;
import com.chua.common.support.utils.StringUtils;

/**
 * 最大mind geolite2 / geoip2 离线 IP 地理位置查询 SPI 实现。
 *
 * <p>基于 GeoLite2-City.mmdb 数据库，支持：国家、省份、城市、经纬度查询。</p>
 * <p>代理检测（VPN/TOR/DataCenter）请使用 {@code utils-support-resource-ip2proxy-starter}。</p>
 *
 * <p>数据库文件缺失或读取失败时本实现不做「构造即抛异常」的强校验：
 * SPI 的默认实现在 {@code ServiceProvider} 构造期会被急切实例化，构造期抛异常
 * 会被静默吞掉并污染默认缓存，导致所有回落路径一起失败。因此这里改为
 * 「记录 WARN + 空读取器」，{@link #query(String)} 直接返回 {@code null}，
 * 由 {@link IpPosition#getCity(String)} 转成 {@link GeoCity#EMPTY}。</p>
 *
 * <p>类路径资源既支持「解压目录 / 本地文件」（{@code file} 协议），
 * 也支持「打包在 jar 内」（{@code jar} 协议）——后者不能用 {@code Path.of(url.toURI())}，
 * 必须走 {@link URL#openStream()} 读入内存后再构建读取器。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi("geoip2")
public class GeoLite2IpPosition implements IpPosition {

    /**
     * 实现名
     */
    private static final String TYPE = "geoip2";

    /**
     * 默认数据库文件路径（类路径 资源名）
     */
    private static final String DEFAULT_DB = "GeoLite2-City.mmdb";

    /**
     * mmdb 数据库文件后缀
     */
    private static final String MMDB_SUFFIX = ".mmdb";

    /**
     * geolite2 数据库读取器（线程安全，可复用）；数据库不可用时为 {@code null}
     */
    private final DatabaseReader reader;

    /**
     * 使用默认 类路径 路径构造。
     */
    public GeoLite2IpPosition() {
        this.reader = open(GeoLite2IpPosition::openDefaultReader, "<classpath:" + DEFAULT_DB + ">");
    }

    /**
     * 指定数据库文件路径构造。
     *
     * @param dbPath geolite2-City.mmdb 文件路径，为空或不可读时降级为空实现
     */
    public GeoLite2IpPosition(String dbPath) {
        this.reader = open(newReaderSupplier(dbPath), dbPath);
    }

    /**
     * 使用输入流构造（适合从 类路径 或网络加载）。
     *
     * @param mmdbStream geolite2-City.mmdb 输入流，为空或不可读时降级为空实现
     */
    public GeoLite2IpPosition(InputStream mmdbStream) {
        this.reader = open(() -> mmdbStream == null
                ? null
                : new DatabaseReader.Builder(mmdbStream).build(), "<stream>");
    }

    /**
     * 使用 SPI 配置构造。
     *
     * <p>{@code plugin.ip.database-file} 在多个 IP 实现之间共用，默认值指向其它数据库
     * （如 {@code classpath:qqwry.dat}），因此只接受 mmdb 文件；未配置 mmdb 路径时回落到
     * 内置类路径资源；数据库缺失时降级为空实现，不抛异常。</p>
     *
     * @param geoSetting 地理数据库配置，为空或未填 mmdb 路径时使用默认类路径资源
     */
    public GeoLite2IpPosition(GeoSetting geoSetting) {
        String path = null == geoSetting ? null : geoSetting.getDatabaseFile();
        if (null != path && path.endsWith(MMDB_SUFFIX)) {
            this.reader = open(newReaderSupplier(path), path);
        } else {
            this.reader = open(GeoLite2IpPosition::openDefaultReader, "<classpath:" + DEFAULT_DB + ">");
        }
    }

    /**
     * 打开读取器，失败时降级为 {@code null}（不抛异常）。
     *
     * @param supplier 读取器供应商
     * @param source   数据来源描述，仅用于日志
     * @return 读取器；不可用时返回 {@code null}
     */
    private static DatabaseReader open(ReaderSupplier supplier, String source) {
        try {
            return supplier.get();
        } catch (Exception e) {
            log.warn("GeoLite2 数据库不可用（{}），IP 归属地查询将返回空结果: {}", source, e.getMessage());
            return null;
        }
    }

    /**
     * 按路径生成读取器供应商；路径为空或文件不存在时返回 {@code null} 读取器。
     *
     * @param dbPath 数据库路径
     * @return 读取器供应商
     */
    private static ReaderSupplier newReaderSupplier(String dbPath) {
        if (StringUtils.isBlank(dbPath)) {
            log.warn("GeoLite2 数据库路径为空，IP 归属地查询将返回空结果");
            return () -> null;
        }
        return () -> {
            File file = Path.of(dbPath).toFile();
            if (!file.isFile() || !file.canRead()) {
                log.warn("GeoLite2 数据库文件不存在或不可读（{}），IP 归属地查询将返回空结果", dbPath);
                return null;
            }
            return new DatabaseReader.Builder(file).build();
        };
    }

    /**
     * 从类路径加载默认数据库（支持 file 与 jar 两种协议）。
     *
     * @return 读取器；未找到或不支持时返回 {@code null}
     * @throws IOException 读取失败
     */
    private static DatabaseReader openDefaultReader() throws IOException {
        URL url = GeoLite2IpPosition.class.getClassLoader().getResource(DEFAULT_DB);
        if (url == null) {
            log.warn("类路径未找到 {}，GeoLite2 IP 归属地查询将返回空结果；"
                    + "如需真实数据请把 GeoLite2-City.mmdb 放入 classpath 或用 databaseFile 指定路径", DEFAULT_DB);
            return null;
        }
        if ("file".equalsIgnoreCase(url.getProtocol())) {
            try {
                File file = new File(url.toURI());
                if (!file.isFile() || !file.canRead()) {
                    log.warn("GeoLite2 数据库文件不存在或不可读（{}），IP 归属地查询将返回空结果", file);
                    return null;
                }
                return new DatabaseReader.Builder(file).build();
            } catch (URISyntaxException e) {
                throw new IOException("解析 GeoLite2 数据库文件路径失败: " + url, e);
            }
        }
        // jar / 其它协议：maxmind 在 build 时会把流读入内存，构建完成后即可关闭
        try (InputStream in = url.openStream()) {
            if (in == null) {
                log.warn("读取类路径 {} 失败，IP 归属地查询将返回空结果", DEFAULT_DB);
                return null;
            }
            return new DatabaseReader.Builder(in).build();
        }
    }

    /**
     * 获取实现类型标识。
     *
     * @return 恒为 {@code geoip2}
     */
    @Override
    public String getType() {
        return TYPE;
    }

    /**
     * 数据库是否可用。
     *
     * @return 读取器已就绪时返回 {@code true}
     */
    public boolean available() {
        return reader != null;
    }

    /**
     * 查询
     */
    @Override
    public IpLocation query(String ip) {
        if (reader == null || StringUtils.isBlank(ip)) {
            return null;
        }
        try {
            InetAddress address = InetAddress.getByName(ip);
            CityResponse response = reader.city(address);
            if (response == null) {
                return null;
            }
            return mapResponse(response);
        } catch (Exception e) {
            log.error("GeoLite2 查询失败: ip={}", ip, e);
            return null;
        }
    }

    /**
     * 经纬度 → 城市信息（geolite2 不支持反向地理编码，返回空对象）。
     */
    @Override
    public GeoCity reverseGeocode(double latitude, double longitude) {
        return GeoCity.EMPTY;
    }

    /**
     * 将 geolite2 响应映射为 {@link IpLocation}。
     * @param response 响应
     * @return 映射响应的结果
     */
    private static IpLocation mapResponse(CityResponse response) {
        IpLocation location = new IpLocation();
        Country country = response.getCountry();
        if (country != null) {
            location.setCountry(country.getNames() != null
                    ? country.getNames().get("zh-CN")
                    : country.getIsoCode());
        }
        Subdivision subdivision = response.getMostSpecificSubdivision();
        if (subdivision != null) {
            location.setProvince(subdivision.getNames() != null
                    ? subdivision.getNames().get("zh-CN")
                    : subdivision.getIsoCode());
        }
        City city = response.getCity();
        if (city != null) {
            location.setCity(city.getNames() != null
                    ? city.getNames().get("zh-CN")
                    : city.getName());
        }
        return location;
    }

    /**
     * 读取器供应商：允许在构造期以受检异常创建读取器。
     */
    @FunctionalInterface
    private interface ReaderSupplier {

        /**
         * 创建读取器。
         *
         * @return 读取器，可为 {@code null}
         * @throws IOException 数据库不可读
         */
        DatabaseReader get() throws IOException;
    }
}