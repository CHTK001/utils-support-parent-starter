package com.chua.mongodb.support.cdc;

import com.chua.common.support.lang.datasource.engine.cdc.CdcEngine;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.datasource.support.cluster.ClusterManager;
import com.chua.datasource.support.middleware.mongodb.MongoManageTarget;
import com.chua.datasource.support.user.UserManager;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * MongoDB CDC / 用户 / 集群三个门户的注册与失败语义测试。
 *
 * <p>MongoDB 服务端不在验收环境里（且 change stream 需要副本集），因此真实链路
 * （change stream 抓到 INSERT/UPDATE/DELETE、副本集成员列表）属未实测项，见模块 docs/MODULE.md §6。
 * 本测试只锁「调用方按别名能否取到、参数违约是否显式拒绝、探测失败是否给出可读原因」——
 * 这几条不依赖真实服务端，也不会因网络抖动假红。</p>
 */
class MongoPortalTest {

    /**
     * 不传连接信息时探测必须给原因，不抛裸异常、不假装可用。
     */
    @Test
    void probeRejectsBlankUrl() {
        CdcEngine engine = ServiceProvider.of(CdcEngine.class).getExtension("mongodb");
        assertNotNull(engine, "mongodb 别名必须在 CdcEngine 索引里登记");
        var capability = engine.probe("   ", "", "", Map.of());
        assertFalse(capability.available());
        assertFalse(capability.reasons().isEmpty(), "必须给出不可用原因");
        assertFalse(capability.hints().isEmpty(), "必须给出修复建议");
    }

    /**
     * 协议判定只认 mongodb/mongo。
     */
    @Test
    void cdcEngineOnlyTakesMongoProtocol() {
        CdcEngine engine = ServiceProvider.of(CdcEngine.class).getExtension("mongodb");
        assertEquals("mongodb-change-stream", engine.kind());
        assertTrue(engine.supports("mongodb"));
        assertTrue(engine.supports("mongo"));
        assertFalse(engine.supports("tidb"));
        assertFalse(engine.supports(null));
    }

    /**
     * 空回调属于调用方违约，必须显式拒绝（不能静默起一个没人消费的游标）。
     */
    @Test
    void subscribeRejectsNullHandler() {
        CdcEngine engine = ServiceProvider.of(CdcEngine.class).getExtension("mongodb");
        assertThrows(IllegalArgumentException.class,
                () -> engine.subscribe("mongodb://127.0.0.1:27017/app", "", "", null, null, null));
        engine.stop();
    }

    /**
     * 用户/集群管理器需要连接目标，必须经 {@code getNewExtension} 带参取用。
     */
    @Test
    void managersRequireTarget() {
        MongoManageTarget target = new MongoManageTarget(0L, "probe", "127.0.0.1", 27017,
                "app", "", "", "");
        assertEquals("mongodb://127.0.0.1:27017/app", target.connectionString());

        UserManager userManager = ServiceProvider.of(UserManager.class)
                .getNewExtension("mongodb", target);
        assertNotNull(userManager, "mongodb 别名必须在 UserManager 索引里登记");
        assertEquals("mongodb", userManager.type());
        assertThrows(IllegalArgumentException.class, () -> userManager.createUser(""),
                "空用户名必须拒绝");

        ClusterManager clusterManager = ServiceProvider.of(ClusterManager.class)
                .getNewExtension("mongodb", target);
        assertNotNull(clusterManager, "mongodb 别名必须在 ClusterManager 索引里登记");
        assertEquals("mongodb", clusterManager.type());
        assertTrue(clusterManager.actions().containsKey("step-down"));
        assertTrue(clusterManager.tasks().isEmpty(), "MongoDB 没有 DDL 任务队列，必须返回空表而不是报错");
        var rejected = clusterManager.execute(new ClusterManager.Command("shutdown", Map.of()));
        assertFalse(rejected.success());
        assertTrue(rejected.message().contains("不支持"), rejected.message());
    }
}
