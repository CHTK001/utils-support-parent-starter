package com.chua.datasource.support.interceptor;

import com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link EngineInterceptor} 门户测试：NoOp 空转口径与自定义拦截器的引擎回调。
 *
 * <p>门户入口 = SPI 按名取实现（{@code engine-interceptor}）的生命周期回调；
 * 自定义拦截器经 SPI 动态注册后由引擎自动发现，在真实查询/更新前后被回调，
 * 断言落在业务结论上：注册表、NoOp 五个回调全空转不抛错、自定义记录器收到
 * before/after 配对与受影响行数、未知实现回 null。</p>
 *
 * <p>说明：NoOp 是框架兜底注册项，{@code getExtension} 对未知名称的回落口径
 * 与 {@code @SpiDefault} 实现有关，本类只断言已注册名可取到 NoOp 实现本身。</p>
 */
class EngineInterceptorTest {

    public static class SampleUser {
        private Long id;
        private String name;

        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
    }

    public static class RecordingInterceptor implements EngineInterceptor {
        static final List<String> EVENTS = new CopyOnWriteArrayList<>();

        final List<String> events = EVENTS;

        @Override
        public void beforeQuery(String ql, Object[] params) {
            events.add("beforeQuery:" + ql);
        }

        @Override
        public void afterQuery(String ql, Object[] params, List<?> result) {
            events.add("afterQuery:" + ql + ":" + (result == null ? -1 : result.size()));
        }

        @Override
        public void beforeUpdate(String ql, Object[] params) {
            events.add("beforeUpdate:" + ql);
        }

        @Override
        public void afterUpdate(String ql, Object[] params, int affected) {
            events.add("afterUpdate:" + ql + ":" + affected);
        }

        @Override
        public void onError(String ql, Object[] params, RuntimeException e) {
            events.add("onError:" + ql + ":" + e.getMessage());
        }
    }

    @Test
    void noopInterceptorIsRegisteredAndDoesNothing() {
        Set<String> names = ServiceProvider.of(EngineInterceptor.class).getExtensions();
        assertTrue(names.contains("ENGINE-INTERCEPTOR"), "注册表必须含 ENGINE-INTERCEPTOR，实际 " + names);
        EngineInterceptor interceptor = ServiceProvider.of(EngineInterceptor.class).getExtension("engine-interceptor");
        assertNotNull(interceptor);
        assertEquals(NoOpEngineInterceptor.class, interceptor.getClass());
        assertDoesNotThrow(() -> {
            interceptor.beforeQuery("select 1", new Object[]{1});
            interceptor.afterQuery("select 1", new Object[]{1}, List.of("a"));
            interceptor.beforeUpdate("update t", new Object[0]);
            interceptor.afterUpdate("update t", new Object[0], 3);
            interceptor.onError("bad", new Object[0], new RuntimeException("x"));
            interceptor.beforeQuery(null, null);
            interceptor.afterQuery(null, null, null);
        }, "NoOp 的五个回调必须全空转，不得抛错或改变入参");
    }

    @Test
    void customInterceptorReceivesEngineCallbacks() throws Exception {
        // 拦截器经 SPI 动态注册后由 AbstractEngine.interceptors() 自动发现（无 addInterceptor API）；
        // 注册必须显式走 Class 重载——传 Class 字面量会误选 (String, Object) 把类对象当实例注册。
        RecordingInterceptor.EVENTS.clear();
        ServiceProvider.of(EngineInterceptor.class).register("portal-recording", (Class) RecordingInterceptor.class);
        try {
            com.chua.datasource.support.engine.InMemoryEngine engine =
                    new com.chua.datasource.support.engine.InMemoryEngine();
            SampleUser user = new SampleUser();
            user.setId(1L);
            user.setName("a");
            engine.insert(SampleUser.class, user);
            List<?> rows = engine.querySql("SELECT id FROM sample_user");

            assertEquals(1, rows.size(), "真实查询必须返回 1 行");
            assertTrue(RecordingInterceptor.EVENTS.stream().anyMatch(e -> e.startsWith("beforeQuery")),
                    "查询前回调必须被引擎真实触发，实际 " + RecordingInterceptor.EVENTS);
            assertTrue(RecordingInterceptor.EVENTS.stream().anyMatch(e -> e.equals("afterQuery:SELECT id FROM sample_user:1")),
                    "查询后回调必须带结果行数，实际 " + RecordingInterceptor.EVENTS);
            // insert 走实体 API、不走 executeSql 的 interceptUpdate，不触发 before/afterUpdate 是真实口径：
            assertEquals(false, RecordingInterceptor.EVENTS.stream().anyMatch(e -> e.startsWith("beforeUpdate")),
                    "实体 insert 不走原生语句拦截链，beforeUpdate 不得被触发，实际 " + RecordingInterceptor.EVENTS);
        } finally {
            ServiceProvider.of(EngineInterceptor.class).unregister("portal-recording",
                    com.chua.common.support.spi.resolver.ServiceLoaderServiceResolver.class);
        }
    }

    @Test
    void unknownInterceptorNameReturnsNull() {
        assertNull(ServiceProvider.of(EngineInterceptor.class).getExtension("no-such-interceptor"),
                "未知实现在无默认回落时必须返回 null");
    }
}
