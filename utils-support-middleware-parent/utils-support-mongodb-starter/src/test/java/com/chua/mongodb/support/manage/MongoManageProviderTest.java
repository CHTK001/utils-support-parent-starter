package com.chua.mongodb.support.manage;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.datasource.support.middleware.mongodb.MongoManageProvider;
import com.chua.datasource.support.middleware.mongodb.MongoManageTarget;
import com.chua.datasource.support.middleware.mongodb.MongoTestResult;
import com.chua.mongodb.support.query.MongoQueryConnectors;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link MongoManageProvider} 门户测试：Mongo 管理面注册与非法输入拒绝。
 *
 * <p>门户入口 = SPI 按名取 {@code mongodb} 实现。真实库读写需真实 MongoDB
 * （C 级，本机无服务器），本类只断言离线可证结论：注册表、Target 规整
 * （默认端口/默认库）、空主机时 {@code test} 回 {@code connected=false}
 * 带可读原因而不是抛异常或谎报连通、写语句经只读白名单显式拒绝、
 * 未知实现回 {@code null}。真实查询标未实测。</p>
 *
 * <p>类路径口径：需 mongodb-driver-sync/core/bson 5.8 与 datasource-starter
 * 在路径上，缺驱动时 SPI 实例化被吞、注册表为空（探针实测）。</p>
 */
class MongoManageProviderTest {

    private static MongoManageTarget emptyTarget() {
        return new MongoManageTarget(0, "probe", "", 0, "", "", "", "");
    }

    @Test
    void mongoProviderIsRegistered() {
        Set<String> names = ServiceProvider.of(MongoManageProvider.class).getExtensions();
        assertTrue(names.contains("MONGODB"), "注册表必须含 MONGODB，实际 " + names);
        MongoManageProvider provider = ServiceProvider.of(MongoManageProvider.class).getExtension("mongodb");
        assertNotNull(provider);
        assertEquals(MongoManageProviderImpl.class, provider.getClass());
        assertEquals("mongodb", provider.name());
        assertNull(ServiceProvider.of(MongoManageProvider.class).getExtension("no-such-mongo"),
                "未知实现必须返回 null");
    }

    @Test
    void targetDefaultsAreNormalized() {
        MongoManageTarget target = emptyTarget();
        assertEquals(27017, target.effectivePort(), "未填端口必须取默认 27017");
        assertEquals("admin", target.effectiveDatabase(), "未填库必须取默认 admin");
        assertThrows(IllegalStateException.class, target::connectionString,
                "空主机连接串必须显式拒绝");
    }

    @Test
    void testWithEmptyHostReportsDisconnected() {
        MongoManageProvider provider = ServiceProvider.of(MongoManageProvider.class).getExtension("mongodb");
        assertNotNull(provider);
        MongoTestResult result = provider.test(emptyTarget());
        assertNotNull(result);
        assertFalse(result.connected(), "空主机必须回 connected=false");
        assertNotNull(result.message(), "失败原因必须可读");
    }

    @Test
    void writeStatementIsRejectedByReadOnlyWhitelist() {
        MongoManageProvider provider = ServiceProvider.of(MongoManageProvider.class).getExtension("mongodb");
        assertNotNull(provider);
        assertThrows(IllegalArgumentException.class,
                () -> provider.query(emptyTarget(), "", "db.users.drop()"),
                "写语句必须经只读白名单显式拒绝");
    }

    @Test
    void mongoQueryPortalParsesReadOnlyShellShape() {
        var connector = MongoQueryConnectors.of("mongodb");
        var query = connector.parse("db.users.find({age: {$gte: 18}}, {name: 1}).sort({age: -1}).skip(2).limit(5)");
        assertEquals("users", query.collection());
        assertEquals("find", query.method());
        assertTrue(query.filter().keySet().contains("age"));
        assertEquals(18, ((org.bson.Document) query.filter().get("age")).getInteger("$gte"));
        assertEquals(1, query.projection().getInteger("name"));
        assertEquals(2, query.skip());
        assertEquals(5, query.limit());
        assertEquals(-1, query.sort().getInteger("age"));
    }

    @Test
    void mongoQueryPortalRejectsWritesAndLeavesAggregatePipelineStructured() {
        var connector = MongoQueryConnectors.of("mongodb");
        assertThrows(IllegalArgumentException.class, () -> connector.parse("db.users.drop()"));
        var aggregate = connector.parse("db.users.aggregate([{$match: {active: true}}, {$group: {_id: '$team'}}])");
        assertEquals("aggregate", aggregate.method());
        assertEquals("$group", aggregate.pipeline().get(1).keySet().iterator().next());
        assertThrows(IllegalArgumentException.class,
                () -> connector.validatePipeline("[{$out: 'archive'}]"));
        assertThrows(IllegalArgumentException.class,
                () -> connector.validatePipeline("[{$merge: 'archive'}]"));
    }

    @Test
    void mongoQueryPortalIsRegisteredByItsOwnSpiIndex() {
        assertTrue(ServiceProvider.of(com.chua.mongodb.support.query.MongoQueryConnector.class)
                .getExtensions().contains("MONGODB"));
        assertNotNull(MongoQueryConnectors.of("mongodb"));
        assertThrows(IllegalArgumentException.class,
                () -> MongoQueryConnectors.of("not-mongodb"));
    }
}
