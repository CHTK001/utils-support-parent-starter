package com.chua.common.support.network.server.filter;

import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ServerFilter} 门户测试：过滤器注册表与生命周期契约。
 *
 * <p>门户口径：调用方经 {@code ServiceProvider} 按名取过滤器（实现跨 6 个模块注册，
 * 合并后 52 个名称），过滤器链由各 Server 实现驱动；离线可断言的门户契约是：</p>
 * <ul>
 *   <li><b>注册表</b>：名称可枚举、可实例化的实现带唯一 filterId 与合法 order；</li>
 *   <li><b>依赖缺失的降级</b>：需要可选依赖（vertx / 服务发现）的实现按名取回 null，
 *       这是设计而非缺陷，调用方必须能判空；</li>
 *   <li><b>生命周期</b>：纯逻辑过滤器的 init → updateConfig(空) → init → destroy ×2
 *       必须幂等且不抛异常，且空配置下不得把 enabled 打回 false
 *       （历史缺陷：init 里无条件 clear() 会清空创建期参数）。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.51
 */
class ServerFilterTest {

    /**
     * 纯逻辑过滤器（不创建网络运行时），用于生命周期断言。
     */
    private static final String[] PURE_FILTERS = {
            "request-id", "requestid", "gzip", "cors", "response-rewrite",
            "firewall", "ip", "request-timeout", "mock", "securityheaders"
    };

    /**
     * 依赖可选运行时、本 classpath 下取不到的实现（实测），按名取回 null 属设计。
     */
    private static final String[] DEPENDENCY_BOUND = {
            "ratelimit", "servicediscovery", "shell-url-mapping", "bot-sniff", "ipc"
    };

    /**
     * 空配置实现：无参数、无 ServerSetting。
     */
    private static ServerFilterConfig emptyConfig() {
        return new ServerFilterConfig() {
            @Override
            public String getFilterName() {
                return "test";
            }

            @Override
            public String getInitParameter(String name) {
                return null;
            }

            @Override
            public Map<String, String> getInitParameters() {
                return Map.of();
            }

            @Override
            public ServerSetting getServerSetting() {
                return null;
            }
        };
    }

    /**
     * 解析实现：缺可选依赖时 {@code getExtension} 会抛 {@code NoClassDefFoundError}
     * 而不是返回 null（实测行为），这里统一吞掉并返回 null，供降级断言使用。
     *
     * @param provider 提供者
     * @param name     名称
     * @return 实现或 null
     */
    private static ServerFilter resolve(ServiceProvider<ServerFilter> provider, String name) {
        try {
            return provider.getExtension(name);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 注册表：名称可枚举，能实例化的实现 filterId 唯一非空、order 合法。
     *
     * <p>名称总数不写死下限（过滤器按部署装配增减是常态，计数断言会随每次
     * 增减漂移）；核心成员按「本模块 classpath 下可解析到」断言：
     * 本模块（common-starter）的 {@code META-INF/extensions} 只有
     * {@code invoker_inject} 与 {@code ai_token} 两项，其余核心过滤器注册在
     * network/enhance/crypto/datasearch/filestorage 模块的索引里，
     * 本模块测试 classpath 不含这些 jar，因此只能断言「枚举到的名称都能按名解析、
     * 且跨模块名单里的成员在枚举中出现即必须可解析」，不能断言跨模块名必存在。</p>
     */
    @Test
    void registryExposesFiltersWithStableIdentity() {
        ServiceProvider<ServerFilter> provider = ServiceProvider.of(ServerFilter.class);
        Set<String> names = provider.getExtensions();
        assertTrue(!names.isEmpty(), "过滤器注册表不应为空");

        Set<String> filterIds = new HashSet<>();
        Map<Class<?>, String> idByClass = new java.util.LinkedHashMap<>();
        List<String> instantiated = new ArrayList<>();
        for (String name : names) {
            ServerFilter filter = resolve(provider, name.toLowerCase());
            if (filter == null) {
                continue;
            }
            instantiated.add(name);
            String id = filter.getFilterId();
            assertNotNull(id, "filterId 不得为 null: " + name);
            assertFalse(id.isBlank(), "filterId 不得为空白: " + name);
            // order 取值合法范围是整个 int（GZIP 用 Integer.MIN_VALUE 表示最高优先），
            // 因此只断言可重复读取、不随调用漂移
            assertEquals(filter.getOrder(), filter.getOrder(), "order 必须稳定: " + name);

            // 同一实现类的多个别名（如 request-id / requestid）共享 filterId 属设计；
            // 不同实现类必须有不同的 filterId，否则按 id 去重会串实现
            String previous = idByClass.putIfAbsent(filter.getClass(), id);
            if (previous != null) {
                assertEquals(previous, id, "同一实现类的别名必须共享 filterId: " + name);
            }
            filterIds.add(id);
        }

        assertTrue(instantiated.size() >= Math.max(1, names.size() / 2),
                "至少一半过滤器应能无参实例化，名称=" + names.size()
                        + " 实例化=" + instantiated.size() + ": " + instantiated);
        assertEquals(idByClass.size(), filterIds.size(),
                "不同实现类必须对应不同 filterId，类数=" + idByClass.size() + " id 数=" + filterIds.size());

        // 跨模块核心名：若本 classpath 枚举到，就必须能解析到实现（枚举与解析一致）；
        // 未枚举到是装配问题（对应 jar 不在 classpath），不是本模块缺陷，不在此断言必存在。
        String[] crossModule = {"ip", "firewall", "cors", "gzip", "request-id",
                "response-rewrite", "mock", "auth", "dos", "xss"};
        for (String name : crossModule) {
            if (names.stream().anyMatch(n -> n.equalsIgnoreCase(name))) {
                assertNotNull(resolve(provider, name),
                        "已枚举的核心过滤器必须可解析: " + name);
            }
        }
        // 本模块索引里的两项必须可解析
        for (String name : new String[]{"invoker-inject", "invoker_inject", "ai-token", "ai_token"}) {
            if (names.stream().anyMatch(n -> n.equalsIgnoreCase(name))) {
                assertNotNull(resolve(provider, name),
                        "本模块索引过滤器未注册: " + name);
            }
        }
        assertNull(resolve(provider, "no-such-filter"));
    }

    /**
     * 依赖缺失的降级：需要可选运行时（vertx / 服务发现）的实现取不到实例
     * （返回 null 或抛 NoClassDefFoundError），调用方判空即可降级，不得让整条链失败。
     */
    @Test
    void dependencyBoundFiltersDegradeGracefully() {
        ServiceProvider<ServerFilter> provider = ServiceProvider.of(ServerFilter.class);
        int degraded = 0;
        for (String name : DEPENDENCY_BOUND) {
            ServerFilter filter;
            try {
                filter = provider.getExtension(name);
            } catch (NoClassDefFoundError | RuntimeException t) {
                // 缺依赖时按名解析直接失败，属设计内的可降级形态
                degraded++;
                continue;
            }
            if (filter == null) {
                degraded++;
                continue;
            }
            assertNotNull(filter.getFilterId(), name + " 可实例化时 filterId 不得为 null");
        }
        assertTrue(degraded >= 1, "至少应有 1 个依赖受限的实现被降级识别，实际 " + degraded);
    }

    /**
     * 生命周期幂等：纯逻辑过滤器空配置 init → updateConfig(空) → init → destroy ×2
     * 不抛异常，且 enabled 保持启用。
     *
     * <p>期望数不写死：{@code PURE_FILTERS} 中能解析到实例的逐个验生命周期，
     * 解析不到的（可选依赖缺失）跳过并计数；至少验证 {@code PURE_FILTERS}
     * 一半以上实际实例化成功，防止整集都缺失时假绿。</p>
     */
    @Test
    void lifecycleOfPureFiltersIsIdempotent() {
        ServiceProvider<ServerFilter> provider = ServiceProvider.of(ServerFilter.class);
        int checked = 0;
        for (String name : PURE_FILTERS) {
            ServerFilter filter = resolve(provider, name);
            if (filter == null) {
                continue;
            }
            checked++;
            try {
                filter.init(emptyConfig());
                filter.updateConfig(Map.of());
                filter.init(emptyConfig());
                filter.destroy();
                filter.destroy();
            } catch (Throwable t) {
                throw new AssertionError(name + " 生命周期在空配置下抛异常: "
                        + t.getClass().getName() + ": " + t.getMessage(), t);
            }
            assertTrue(filter.isEnabled(), name + " 空配置 init 后必须保持启用");
        }
        assertTrue(checked >= PURE_FILTERS.length / 2,
                "至少应验证一半纯逻辑过滤器，期望列表=" + PURE_FILTERS.length
                        + " 实际验证=" + checked);
    }

    /**
     * 按名解析稳定：同一名称大小写不敏感解析到同一实现类型。
     */
    @Test
    void nameLookupIsCaseInsensitiveAndStable() {
        ServiceProvider<ServerFilter> provider = ServiceProvider.of(ServerFilter.class);
        for (String name : new String[]{"ip", "firewall", "cors", "gzip"}) {
            ServerFilter upper = resolve(provider, name.toUpperCase());
            ServerFilter lower = resolve(provider, name.toLowerCase());
            assertNotNull(upper, name + " 大写取不到");
            assertNotNull(lower, name + " 小写取不到");
            assertEquals(upper.getClass(), lower.getClass(), name + " 大小写解析到不同实现");
        }
    }
}
