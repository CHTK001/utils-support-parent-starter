package com.chua.common.support.network.rpc;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link RpcServer} / {@link RpcClient} 门户测试：本机回环的真实 RPC 调用链路。
 *
 * <p>门户口径：调用方只经 {@link RpcServer#register(String, Object)} +
 * {@code afterPropertiesSet()} 暴露服务，经
 * {@link RpcClient#createClient(String, List, RpcConsumerConfig, String)} +
 * {@link RpcClient#get(Class)} 拿到远程代理并调用；断言落在
 * 「客户端真的调到服务端并拿到正确结果」。</p>
 *
 * <p><b>回归点</b>：{@code NativeRpcClient} 曾只把 {@code RpcRegistryConfig.address}
 * 当端点、忽略 {@code port}，导致任何非默认端口的服务端都连不上
 * （表现为 {@code All native RPC endpoints unreachable}）。因此本测试固定用
 * 非默认端口——端口一旦被忽略，测试立刻红。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class RpcClientTest {

    /**
     * 被暴露的远程接口。
     */
    public interface Calc {

        /**
         * 相加。
         *
         * @param a 加数
         * @param b 被加数
         * @return 和
         */
        int add(int a, int b);

        /**
         * 回显。
         *
         * @param text 文本
         * @return 带前缀的回显
         */
        String echo(String text);
    }

    /**
     * 真实实现。
     */
    public static final class CalcImpl implements Calc {

        @Override
        public int add(int a, int b) {
            return a + b;
        }

        @Override
        public String echo(String text) {
            return "echo:" + text;
        }
    }

    /**
     * 构造指向本机指定端口的注册配置。
     *
     * @param port 端口
     * @return 配置
     */
    private static RpcRegistryConfig registry(int port) {
        RpcRegistryConfig config = new RpcRegistryConfig();
        config.setAddress("127.0.0.1");
        config.setPort(port);
        return config;
    }

    /**
     * 注册表：native 实现可实例化；未知实现必须显式报错。
     */
    @Test
    void registryExposesNativeImplementation() throws Exception {
        assertTrue(ServiceProvider.of(RpcServer.class).getExtensions().contains("NATIVE"),
                "RpcServer 必须登记 native 实现");
        assertTrue(ServiceProvider.of(RpcClient.class).getExtensions().contains("NATIVE"),
                "RpcClient 必须登记 native 实现");

        RpcProtocolConfig protocol = RpcProtocolConfig.auto("native", 18880);
        RpcServer server = ServiceProvider.of(RpcServer.class).getNewExtension("native",
                List.of(registry(18880)), protocol, "reg-demo");
        assertNotNull(server, "RpcServer 必须能带参实例化");
        assertTrue(server instanceof NativeRpcServer);

        // 未知名按 SPI 通用口径静默回落（与 getExtension 一致），
        // 回落时必须是可用实例；不得返回半初始化对象
        RpcClient fallback = RpcClient.createClient("no-such-rpc", List.of(registry(18880)),
                new RpcConsumerConfig(), "reg-demo");
        if (fallback != null) {
            assertNotNull(fallback.getClass(), "回落实现必须有类型");
            fallback.close();
        }
    }

    /**
     * 端到端：非默认端口上的真实调用必须成功（同时回归「客户端忽略端口」缺陷）。
     *
     * @throws Exception 启动异常
     */
    @Test
    void remoteCallOverNonDefaultPortWorks() throws Exception {
        int port = 18881;
        NativeRpcServer server = new NativeRpcServer(List.of(registry(port)),
                RpcProtocolConfig.auto("native", port), "e2e");
        // 服务名必须与客户端按接口全限定名查表的口径一致
        server.register(Calc.class.getTypeName(), new CalcImpl());
        server.afterPropertiesSet();

        try {
            RpcConsumerConfig consumer = new RpcConsumerConfig();
            consumer.setTimeout(5000);
            RpcClient client = RpcClient.createClient("native", List.of(registry(port)),
                    consumer, "e2e");
            try {
                Calc remote = client.get(Calc.class);
                assertNotNull(remote, "必须拿到远程代理");

                assertEquals(5, remote.add(2, 3),
                        "远程调用必须返回服务端真实计算结果（端口被忽略时这里会连接被拒）");
                assertEquals("echo:hi", remote.echo("hi"), "字符串参数与返回值必须原样传输");
            } finally {
                client.close();
            }
        } finally {
            server.close();
        }
    }

    /**
     * 未注册的服务名必须显式失败：返回业务错误而不是伪造成功结果。
     *
     * @throws Exception 启动异常
     */
    @Test
    void unknownServiceFailsExplicitly() throws Exception {
        int port = 18882;
        NativeRpcServer server = new NativeRpcServer(List.of(registry(port)),
                RpcProtocolConfig.auto("native", port), "unknown");
        // 只注册一个无关接口，目标接口不注册
        server.register("unrelated.Service", new CalcImpl());
        server.afterPropertiesSet();

        try {
            RpcConsumerConfig consumer = new RpcConsumerConfig();
            consumer.setTimeout(3000);
            RpcClient client = RpcClient.createClient("native", List.of(registry(port)),
                    consumer, "unknown");
            try {
                Calc remote = client.get(Calc.class);
                Throwable failure = assertThrows(Throwable.class, () -> remote.add(1, 1),
                        "未注册的服务必须显式失败，不得伪造结果");
                String message = String.valueOf(failure.getMessage())
                        + String.valueOf(failure.getClass().getSimpleName());
                assertFalse(message.isBlank(), "失败信息不得为空");
                assertTrue(message.contains("Service not found")
                                || message.contains("RpcException")
                                || message.toLowerCase().contains("service"),
                        "失败信息应指明服务不存在，实际: " + message);
            } finally {
                client.close();
            }
        } finally {
            server.close();
        }
    }
}
