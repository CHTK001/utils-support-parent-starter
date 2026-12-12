package com.chua.common.support.network.server.resolver;

import com.chua.common.support.network.server.ServerAttribute;
import com.chua.common.support.network.server.request.ServerRequest;
import com.chua.common.support.network.server.response.ServerResponse;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link HandlerMethodArgumentResolver} 门户测试：default 解析器的按名取值。
 *
 * <p>门户入口 = {@code ServiceProvider.of(HandlerMethodArgumentResolver.class).getExtension("default")}；
 * 请求为接口的最小真实实现（参数表 + 属性表，路径变量经
 * {@link ServerAttribute} 写入），不是 mock 产品逻辑——被测对象是解析器本身。
 * 断言落在「支持类型集、ServerRequest/Response 直通、路径变量优先于查询参数、
 * int/long/boolean 转换、缺失给类型零值、Object/double 不支持」上。</p>
 */
class HandlerMethodArgumentResolverTest {

    public static class Handler {
        public void handle(ServerRequest req, ServerResponse resp, String name,
                           int count, long total, boolean flag, Object other, double ratio) {
        }
    }

    private static ServerRequest request(Map<String, String> params) {
        Map<String, Object> attrs = new LinkedHashMap<>();
        return (ServerRequest) Proxy.newProxyInstance(
                HandlerMethodArgumentResolverTest.class.getClassLoader(),
                new Class<?>[]{ServerRequest.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getParam":
                            return params.get((String) args[0]);
                        case "getParams":
                            return params;
                        case "getAttribute":
                            return attrs.get((String) args[0]);
                        case "setAttribute":
                            attrs.put((String) args[0], args[1]);
                            return null;
                        case "getAttributes":
                            return attrs;
                        default:
                            Class<?> rt = method.getReturnType();
                            if (rt == boolean.class) {
                                return false;
                            }
                            if (rt.isPrimitive()) {
                                return 0;
                            }
                            return null;
                    }
                });
    }

    private static ServerResponse response() {
        return (ServerResponse) Proxy.newProxyInstance(
                HandlerMethodArgumentResolverTest.class.getClassLoader(),
                new Class<?>[]{ServerResponse.class}, (proxy, method, args) -> null);
    }

    private static HandlerMethodArgumentResolver resolver() {
        HandlerMethodArgumentResolver resolver =
                ServiceProvider.of(HandlerMethodArgumentResolver.class).getExtension("default");
        assertNotNull(resolver, "default 参数解析器必须已注册");
        return resolver;
    }

    private static Method handleMethod() throws Exception {
        return Handler.class.getMethod("handle", ServerRequest.class, ServerResponse.class,
                String.class, int.class, long.class, boolean.class, Object.class, double.class);
    }

    @Test
    void defaultResolverIsRegisteredAndSupportSet() throws Exception {
        Set<String> names = ServiceProvider.of(HandlerMethodArgumentResolver.class).getExtensions();
        assertEquals(Set.of("DEFAULT"), names, "注册表必须只有 DEFAULT，实际 " + names);
        HandlerMethodArgumentResolver resolver = resolver();
        Method m = handleMethod();
        ServerRequest req = request(Map.of());
        assertTrue(resolver.isSupport(m, 0, req), "ServerRequest 参数必须支持");
        assertTrue(resolver.isSupport(m, 1, req), "ServerResponse 参数必须支持");
        assertTrue(resolver.isSupport(m, 2, req), "String 参数必须支持");
        assertTrue(resolver.isSupport(m, 3, req), "int 参数必须支持");
        assertTrue(resolver.isSupport(m, 4, req), "long 参数必须支持");
        assertTrue(resolver.isSupport(m, 5, req), "boolean 参数必须支持");
        assertFalse(resolver.isSupport(m, 6, req), "Object 参数不得支持");
        assertFalse(resolver.isSupport(m, 7, req), "double 参数不得支持（本实现未声明）");
    }

    @Test
    void pathVariablesWinOverQueryParamsAndTypesConvert() throws Exception {
        HandlerMethodArgumentResolver resolver = resolver();
        Method m = handleMethod();
        Map<String, String> params = new LinkedHashMap<>();
        params.put("name", "from-query");
        params.put("count", "42");
        params.put("total", "123456789");
        params.put("flag", "true");
        ServerRequest req = request(params);
        ServerAttribute.setPathVariables(req, Map.of("name", "from-path"));
        ServerResponse resp = response();

        assertSame(req, resolver.resolve(m, 0, req, resp), "ServerRequest 参数必须直通原实例");
        assertSame(resp, resolver.resolve(m, 1, req, resp), "ServerResponse 参数必须直通原实例");
        assertEquals("from-path", resolver.resolve(m, 2, req, resp),
                "路径变量必须优先于同名查询参数");
        assertEquals(42, resolver.resolve(m, 3, req, resp));
        assertEquals(123456789L, resolver.resolve(m, 4, req, resp));
        assertEquals(Boolean.TRUE, resolver.resolve(m, 5, req, resp));
        assertNull(resolver.resolve(m, 6, req, resp), "不支持的类型必须回 null 而非抛错");
    }

    @Test
    void missingParamsFallBackToTypeZeroValues() throws Exception {
        HandlerMethodArgumentResolver resolver = resolver();
        Method m = handleMethod();
        ServerRequest empty = request(Map.of());
        ServerResponse resp = response();
        assertNull(resolver.resolve(m, 2, empty, resp), "缺失的 String 参数必须为 null");
        assertEquals(0, resolver.resolve(m, 3, empty, resp), "缺失的 int 参数必须为 0");
        assertEquals(0L, resolver.resolve(m, 4, empty, resp), "缺失的 long 参数必须为 0");
        assertEquals(Boolean.FALSE, resolver.resolve(m, 5, empty, resp),
                "缺失的 boolean 参数必须为 false");
    }
}
