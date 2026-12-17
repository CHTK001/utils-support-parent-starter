package com.chua.common.support.config.parser;
import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.condition.Precondition;
import com.chua.common.support.config.source.MapPropertySource;
import com.chua.common.support.config.source.PropertiesMutiPropertySource;
import com.chua.common.support.config.source.PropertySource;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.helpers.DefaultHandler;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.InputStream;
import java.io.StringReader;
import java.util.List;
import java.util.Map;
/**
 * XML
 * <p>
 *           XML
 * </p>
 * <h3>1.                   </h3>
 * <pre>{@code
 * <config>
 *     <server>
 *         <host>localhost</host>
 *         <port>8080</port>
 *     </server>
 *     <database>
 *         <url>jdbc:mysql://localhost:3306/test</url>
 *         <username>root</username>
 *     </database>
 * </config>
 * }</pre>
 *                server.host=localhost, server.port=8080, database.url=...
 *
 * <h3>2.             </h3>
 * <pre>{@code
 * <config>
 *     <property name="server.host" value="localhost"/>
 *     <property name="server.port" value="8080"/>
 *     <property name="app.name">MyApp</property>
 * </config>
 * }</pre>
 *        value
 *                server.host=localhost, server.port=8080, app.name=MyApp
 *
 * <h3>3.                   </h3>
 * <pre>{@code
 * <config>
 *     <server host="localhost" port="8080"/>
 *     <database url="jdbc:mysql://localhost:3306/test">
 *         <pool-size>10</pool-size>
 *     </database>
 * </config>
 * }</pre>
 *                server.host=localhost, server.port=8080, database.url=..., database.pool-size=10
 *
 * <h3>4.       /                      MutiPropertySource   </h3>
 * <pre>{@code
 * <configs>
 *     <item>
 *         <name>config1</name>
 *         <value>1</value>
 *     </item>
 *     <item>
 *         <name>config2</name>
 *         <value>2</value>
 *     </item>
 * </configs>
 * }</pre>
 *
 *
 * @author CH
 * @since 2023-09-05
 */
@Slf4j
@Spi({"xml"})
public class XmlConfigParser implements ConfigParser {
    /**
     * 解析
     */
    @Override
    public PropertySource parse(String urlPath, InputStream is) {
        try {
            DocumentBuilder builder = newDocumentBuilder();
            Document document = builder.parse(is);
            document.getDocumentElement().normalize();

            Element root = document.getDocumentElement();

            // 优先按列表格式解析
            List<Map<String, Object>> listItems = parseAsList(root);
            if (listItems != null) {
                return new PropertiesMutiPropertySource(urlPath, listItems);
            }

            // 其次按 property 键值格式解析
            Map<String, Object> propertyMap = parsePropertyFormat(root);
            if (propertyMap != null) {
                return new MapPropertySource(urlPath, propertyMap);
            }

            // 最后按普通元素结构解析
            Map<String, Object> map = parseElement(root);
            return new MapPropertySource(urlPath, map);
        } catch (Exception e) {
            log.error("解析 XML 配置失败: {}", e.getMessage(), e);
            return PropertySource.EMPTY;
        }
    }
    /**
     * 构建关闭外部实体的 DocumentBuilder。
     * <p>
     * 配置解析不接受 DTD：关闭 DOCTYPE 声明、外部实体与外部 DTD 加载，并把实体解析器
     * 固定成空内容，避免解析不可信来源的 XML 时被用于读本地文件或探测内网（XXE）。
     * </p>
     *
     * @return 关闭外部实体的 DocumentBuilder
     * @throws ParserConfigurationException 解析器不支持该配置时抛出
     */
    private static DocumentBuilder newDocumentBuilder() throws ParserConfigurationException {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        setFeature(factory, "http://apache.org/xml/features/disallow-doctype-decl", true);
        setFeature(factory, "http://xml.org/sax/features/external-general-entities", false);
        setFeature(factory, "http://xml.org/sax/features/external-parameter-entities", false);
        setFeature(factory, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        factory.setExpandEntityReferences(false);
        factory.setXIncludeAware(false);
        DocumentBuilder builder = factory.newDocumentBuilder();
        // 解析失败统一走本类的日志，不让 Xerces 直接往 stderr 打（被拒的 DOCTYPE 会刷屏）
        builder.setErrorHandler(new DefaultHandler());
        // 双保险：即使某个解析器忽略了上面的特性，也不解析任何外部实体
        builder.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("")));
        return builder;
    }

    /**
     * 设置解析器特性；不支持时只告警，不因此让整份配置解析失败。
     *
     * @param factory 文档构建工厂
     * @param feature 特性名
     * @param value   特性值
     */
    private static void setFeature(DocumentBuilderFactory factory, String feature, boolean value) {
        try {
            factory.setFeature(feature, value);
        } catch (ParserConfigurationException e) {
            log.warn("XML 解析器不支持特性: {}", feature);
        }
    }

    /**
     * 解析 AsList。
     *
     *
     *
     * @param root
     * @return                                            null
     */
    private List<Map<String, Object>> parseAsList(Element root) {
        NodeList children = root.getChildNodes();
        List<Element> elements = Wraps.list();
        String firstTagName = null;

        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child.getNodeType() == Node.ELEMENT_NODE) {
                Element elem = (Element) child;
                if (firstTagName == null) {
                    firstTagName = elem.getTagName();
                } else if (!firstTagName.equals(elem.getTagName())) {
                    //
                    return null;
                }
                elements.add(elem);
            }
        }

        //          2
        if (elements.size() < 2) {
            return null;
        }

        List<Map<String, Object>> result = Wraps.list();
        for (Element elem : elements) {
            result.add(parseElement(elem));
        }
        return result;
    }
    /**
     *                 property
     * <p>
     *
     * <ul>
     *     <li>{@code <property name="key" value="value"/>}</li>
     *     <li>{@code <property name="key">value</property>}</li>
     *     <li>{@code <entry key="key" value="value"/>}</li>
     *     <li>{@code <entry key="key">value</entry>}</li>
     * </ul>
     *
     * @param root
     * @return Map                property                 null
     */
    private Map<String, Object> parsePropertyFormat(Element root) {
        NodeList children = root.getChildNodes();
        Map<String, Object> result = Wraps.linkedMap();
        boolean isPropertyFormat = false;

        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child.getNodeType() == Node.ELEMENT_NODE) {
                Element elem = (Element) child;
                String tagName = elem.getTagName();

                //        <property>     <entry>
                if ("property".equalsIgnoreCase(tagName) || "entry".equalsIgnoreCase(tagName)) {
                    //        name/key
                    String name = elem.getAttribute("name");
                    if (name.isEmpty()) {
                        name = elem.getAttribute("key");
                    }

                    if (!name.isEmpty()) {
                        isPropertyFormat = true;

                        //              value
                        String value = elem.getAttribute("value");
                        if (value.isEmpty()) {
                            //
                            value = elem.getTextContent().trim();
                        }
                        result.put(name, value);
                    }
                }
            }
        }

        return isPropertyFormat ? result : null;
    }
    /**
     *              XML
     * @param element 元素，不允许为 null
     * @return 结果映射，无数据时为空映射
     */
    private Map<String, Object> parseElement(Element element) {
        Map<String, Object> result = Wraps.linkedMap();

        //
        NamedNodeMap attributes = element.getAttributes();
        for (int i = 0; i < attributes.getLength(); i++) {
            Node attr = attributes.item(i);
            result.put(attr.getNodeName(), attr.getNodeValue());
        }

        //
        NodeList children = element.getChildNodes();
        Map<String, List<Object>> childMap = Wraps.linkedMap();

        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child.getNodeType() == Node.ELEMENT_NODE) {
                Element childElement = (Element) child;
                String tagName = childElement.getTagName();

                Object value = Precondition.ifTrue(hasOnlyTextContent(childElement))
                        .<Object>ifTrueGet(() -> childElement.getTextContent().trim())
                        .orElse(() -> parseElement(childElement));

                childMap.computeIfAbsent(tagName, k -> Wraps.list()).add(value);
            }
        }

        //
        for (Map.Entry<String, List<Object>> entry : childMap.entrySet()) {
            List<Object> values = entry.getValue();
            Precondition.ifTrue(values.size() == 1)
                    .ifTrue(() -> result.put(entry.getKey(), values.getFirst()))
                    .orElse(() -> result.put(entry.getKey(), values));
        }

        return result;
    }
    /**
     * 是否包含 OnlyTextContent。
     *
     * @param element 元素，不允许为 null
     * @return 是否成功（true 表示成功）
     */
    private boolean hasOnlyTextContent(Element element) {
        NodeList children = element.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i).getNodeType() == Node.ELEMENT_NODE) {
                return false;
            }
        }
        return true;
    }
}
