package com.chua.common.support.network.server.parser;

import com.chua.common.support.network.http.HttpMethod;
import com.chua.common.support.network.server.annotations.RequestMethod;
import com.chua.common.support.network.server.filter.ServerFilter;
import com.chua.common.support.network.server.filter.UrlMappingServerFilter;
import com.chua.common.support.network.server.handler.ServerHandler;
import com.chua.common.support.network.server.http.HttpDefaultServerHandler;
import com.chua.common.support.objects.DefaultObjectContext;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ServerHandlerAnnotationParser} 门户测试：request-method 实现的路由解析。
 *
 * <p>门户入口 = {@code ServiceProvider.of(ServerHandlerAnnotationParser.class).getExtension("request-method")}；
 * Bean 经真实 {@link DefaultObjectContext#registerBean(Object)} 注册，
 * 路由过滤必须是 {@link UrlMappingServerFilter}（否则解析器直接返回空）。
 * 断言落在「类级前缀 + 方法级路径拼成完整路由、HTTP 方法透传、
 * 方法级裸路径双路产出、非 URL 过滤器返回空、未知解析器为 null」上。</p>
 */
class ServerHandlerAnnotationParserTest {

    @RequestMethod("/api")
    public static class ApiCtl {
        @RequestMethod(value = "/users", method = HttpMethod.GET)
        public String users() {
            return "ok";
        }

        @RequestMethod(value = "/items", method = HttpMethod.POST)
        public String items() {
            return "ok2";
        }

        public String helper() {
            return "h";
        }
    }

    /**
     * 共享上下文只注册一次：{@code DefaultObjectContext} 注册表为静态共享，
     * 同名 Bean 第二次 {@code registerBean} 会被拒（探针实证：REG1 OK、REG2 起失败），
     * 故类级共享一份已注册上下文，两个路由用例复用它，只读不重复注册。
     */
    private static final DefaultObjectContext SHARED_CTX = sharedContext();

    private static DefaultObjectContext sharedContext() {
        DefaultObjectContext ctx = new DefaultObjectContext();
        ctx.registerBean(new ApiCtl());
        return ctx;
    }

    @Test
    void bothParsersAreRegistered() {
        Set<String> names = ServiceProvider.of(ServerHandlerAnnotationParser.class).getExtensions();
        assertTrue(names.contains("REQUEST-METHOD") && names.contains("IPC-METHOD"),
                "注册表必须含 REQUEST-METHOD/IPC-METHOD，实际 " + names);
        ServerHandlerAnnotationParser parser =
                ServiceProvider.of(ServerHandlerAnnotationParser.class).getExtension("request-method");
        assertNotNull(parser);
        assertEquals(RequestMethodServerHandlerParser.class, parser.getClass());
        assertEquals(0, parser.getPriority());
    }

    @Test
    void classLevelPrefixAndMethodLevelPathsBothProduceRoutes() {
        DefaultObjectContext ctx = SHARED_CTX;
        ServerHandlerAnnotationParser parser =
                ServiceProvider.of(ServerHandlerAnnotationParser.class).getExtension("request-method");
        List<ServerHandler> handlers = parser.parse(ctx, new UrlMappingServerFilter());
        assertEquals(4, handlers.size(),
                "类级双路（/api 前缀 + 裸路径）× 两方法 = 4 条路由，实际 " + handlers.size());
        List<String> routes = handlers.stream()
                .map(h -> ((HttpDefaultServerHandler) h).method() + " " + ((HttpDefaultServerHandler) h).path())
                .sorted().toList();
        assertEquals(List.of("GET /api/users", "GET /users", "POST /api/items", "POST /items"), routes);
    }

    @Test
    void nonUrlMappingFilterYieldsNoRoutes() {
        DefaultObjectContext ctx = SHARED_CTX;
        ServerHandlerAnnotationParser parser =
                ServiceProvider.of(ServerHandlerAnnotationParser.class).getExtension("request-method");
        ServerFilter mock = ServiceProvider.of(ServerFilter.class).getExtension("mock");
        assertNotNull(mock);
        assertTrue(parser.parse(ctx, mock).isEmpty(),
                "非 UrlMappingServerFilter 时解析器必须返回空（路由归属由该过滤器决定）");
    }

    @Test
    void unknownParserReturnsNull() {
        assertNull(ServiceProvider.of(ServerHandlerAnnotationParser.class).getExtension("no-such-parser"),
                "未知解析器必须返回 null");
    }
}
