package com.chua.common.support.config.parser;

import com.chua.common.support.config.source.PropertiesPropertySource;
import com.chua.common.support.config.source.PropertySource;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.spi.annotations.SpiDescribe;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/**
 * XML 形式的 Properties 解析器（{@code java.util.Properties.loadFromXML} 格式）。
 * <p>
 * 用于 JDK / 老版 Spring Boot 的 {@code .properties.xml} 配置，结构固定为
 * {@code <properties><entry key="a.b">v</entry></properties>}，由 JDK 自带的 XML
 * 支持解析（不加载外部 DTD、不受 XXE 影响）。与 {@link PropertiesConfigParser} 的区别
 * 只在载体：键值语义（扁平、字符串、{@link PropertySource#getInteger(String)} 转换）完全一致。
 * </p>
 *
 * <pre>{@code
 * <?xml version="1.0" encoding="UTF-8"?>
 * <!DOCTYPE properties SYSTEM "http://java.sun.com/dtd/properties.dtd">
 * <properties>
 *     <entry key="server.port">8080</entry>
 * </properties>
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("properties-xml")
@SpiDescribe("XML 形式的 Properties 解析器")
public class PropertiesXmlConfigParser implements ConfigParser {

    /**
     * 解析 XML 形式的 Properties。
     *
     * @param urlPath 配置来源路径或标识符，用于属性源命名与日志
     * @param is      配置输入流，归调用方所有
     * @return 扁平键值属性源；格式非法或读取失败返回 {@link PropertySource#EMPTY}
     */
    @Override
    public PropertySource parse(String urlPath, InputStream is) {
        if (is == null) {
            log.error("读取 XML properties 配置失败: {} 输入流为空", urlPath);
            return PropertySource.EMPTY;
        }
        Properties properties = new Properties();
        try {
            properties.loadFromXML(is);
        } catch (IOException e) {
            log.error("解析 XML properties 配置失败: {}", urlPath, e);
            return PropertySource.EMPTY;
        }
        return new PropertiesPropertySource(urlPath, properties);
    }
}
