package com.chua.opentelemetry.support.otlp;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OTLP 日志桥装配门户测试。
 * <p>
 * 被测能力挂在门户 {@link OtlpLogBridge#install} / {@link OtlpLogBridge#release} 上：
 * 同服务同实例多次安装应复用同一桥并计数，释放一次不拆桥，归零才真正关闭。
 * 不 mock 产品逻辑；端点指向不可达回环地址，本测试只验装配/计数，不发网络请求
 * （桥未被喂日志时发送线程不产出请求）。
 * </p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class OtlpLogBridgePortalTest {

    @AfterEach
    void tearDown() {
        // 强制收尾，避免单例污染其他用例
        OtlpLogBridge.uninstall();
    }

    @Test
    void sameServiceInstallReusesBridgeAndCountsReferences() {
        OtlpSetting setting = OtlpSetting.of("http://127.0.0.1:4318", "", "", "", 5_000L, "http");

        OtlpLogBridge first = OtlpLogBridge.install(setting, "bridge-test", "inst-1");
        OtlpLogBridge second = OtlpLogBridge.install(setting, "bridge-test", "inst-1");

        assertSame(first, second, "同服务同实例再次安装必须复用同一桥，不替换不关旧");
        assertTrue(first.exporting(), "配置可用端点时桥应处于外发模式");

        // 释放一次（模拟先关的客户端）：桥必须还活着，另一个客户端仍可用
        OtlpLogBridge.release();
        assertSame(second, OtlpLogBridge.get(), "释放一次后桥不得被拆（仍有一份引用在用）");
        assertTrue(second.exporting(), "释放一次后桥应仍在外发模式");

        // 再释放归零：真正卸载
        OtlpLogBridge.release();
        assertNull(OtlpLogBridge.get(), "引用归零后桥必须卸载");
    }

    @Test
    void differentServiceInstallReplacesBridge() {
        OtlpLogBridge first = OtlpLogBridge.install(null, "svc-a", "inst-1");
        assertNotNull(first);

        OtlpLogBridge second = OtlpLogBridge.install(null, "svc-b", "inst-1");

        assertTrue(second != first, "服务名不同必须新建桥（旧桥随之关闭），不能复用错位");
        assertSame(second, OtlpLogBridge.get(), "当前桥应是刚安装的 svc-b 实例");

        OtlpLogBridge.release();
        assertNull(OtlpLogBridge.get(), "新桥释放归零后应卸载干净");
    }

    @Test
    void uninstallClearsEvenWhenReferenced() {
        OtlpSetting setting = OtlpSetting.of("http://127.0.0.1:4318");
        OtlpLogBridge first = OtlpLogBridge.install(setting, "svc-x", "inst-1");
        OtlpLogBridge second = OtlpLogBridge.install(setting, "svc-x", "inst-1");
        assertSame(first, second);

        OtlpLogBridge.uninstall();

        assertNull(OtlpLogBridge.get(), "强制卸载应清掉全部引用并关闭");
        // 卸载后再 release 是 no-op，不得抛错或复活
        OtlpLogBridge.release();
        assertNull(OtlpLogBridge.get());
    }
}
