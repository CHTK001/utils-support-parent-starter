package com.chua.mongodb.support.query;

import com.chua.common.support.spi.ServiceProvider;

import java.util.Set;

/** MongoDB 查询门户入口。 */
public final class MongoQueryConnectors {

    private MongoQueryConnectors() {
    }

    /**
     * 取 Mongo 查询解析器。
     *
     * @param name SPI 名称
     * @return 解析器
     */
    public static MongoQueryConnector of(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Mongo 查询门户名称不能为空");
        }
        MongoQueryConnector connector = ServiceProvider.of(MongoQueryConnector.class).getExtension(name);
        if (connector == null) {
            throw new IllegalArgumentException("未注册的 Mongo 查询门户: " + name
                    + "，已注册: " + languages());
        }
        return connector;
    }

    /**
     * 已注册门户名。
     *
     * @return 扩展名
     */
    public static Set<String> languages() {
        return ServiceProvider.of(MongoQueryConnector.class).getExtensions();
    }
}
