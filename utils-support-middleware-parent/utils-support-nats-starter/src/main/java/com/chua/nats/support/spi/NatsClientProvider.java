package com.chua.nats.support.spi;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import com.chua.datasource.support.middleware.MiddlewareCapability;
import com.chua.datasource.support.middleware.MiddlewareClientProvider;
import com.chua.datasource.support.middleware.MiddlewareConnectRequest;
import com.chua.datasource.support.middleware.MiddlewareDocument;
import com.chua.datasource.support.middleware.MiddlewareQueryResult;
import com.chua.datasource.support.middleware.MiddlewareTestResult;
import com.chua.datasource.support.middleware.MiddlewareTreeNode;
import com.chua.nats.support.client.NatsClient;
import io.nats.client.api.ServerInfo;
import io.nats.client.api.StreamInfo;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * NATS 中间件管理面实现（数据源中心按 {@code type=nats} 取用）。
 *
 * <p>能力范围：连接测试、JetStream Stream 列表与 Subject 展开。KV 桶在 JetStream 里
 * 表现为 {@code KV_<bucket>} 流，这里按名前缀识别并标注。只读浏览；不提供消息查询与
 * 详情（NATS 核心协议没有「按 offset 取历史消息」的能力，JetStream 消费会移动位点，
 * 不属于只读浏览语义）。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
@Spi(value = "nats", order = 200)
public class NatsClientProvider implements MiddlewareClientProvider {

    /**
     * KV 桶在 JetStream 中的流名前缀
     */
    private static final String KV_PREFIX = "KV_";

    @Override
    public String name() {
        return "nats";
    }

    @Override
    public String displayName() {
        return "NATS";
    }

    @Override
    public int defaultPort() {
        return 4222;
    }

    @Override
    public MiddlewareCapability capability() {
        return MiddlewareCapability.browseOnly("Stream / KV 桶", "Subject");
    }

    @Override
    public MiddlewareTestResult test(MiddlewareConnectRequest request) {
        try (NatsClient client = client(request).start()) {
            ServerInfo info = client.getServerInfo();
            String version = info == null ? "" : info.getVersion();
            return MiddlewareTestResult.ok(version == null ? "" : version,
                    "NATS " + (info == null ? "" : info.getServerId()));
        } catch (Exception e) {
            return MiddlewareTestResult.fail(rootMessage(e));
        }
    }

    @Override
    public List<MiddlewareTreeNode> listTopNodes(MiddlewareConnectRequest request) {
        List<MiddlewareTreeNode> out = new ArrayList<>();
        try (NatsClient client = client(request).start()) {
            for (String stream : client.jetStream().listStreams()) {
                boolean kv = stream.startsWith(KV_PREFIX);
                out.add(new MiddlewareTreeNode(stream, kv ? stream.substring(KV_PREFIX.length()) : stream,
                        kv ? "KV 桶" : "JetStream Stream", null));
            }
        } catch (Exception e) {
            return List.of();
        }
        out.sort((a, b) -> a.key().compareTo(b.key()));
        return out;
    }

    @Override
    public List<MiddlewareTreeNode> listChildren(MiddlewareConnectRequest request, String parentKey) {
        if (StringUtils.isBlank(parentKey)) {
            return List.of();
        }
        List<MiddlewareTreeNode> out = new ArrayList<>();
        try (NatsClient client = client(request).start()) {
            StreamInfo info = client.jetStream().getStream(parentKey);
            if (info == null || info.getConfiguration() == null) {
                return List.of();
            }
            for (String subject : info.getConfiguration().getSubjects()) {
                out.add(MiddlewareTreeNode.of(subject, subject));
            }
        } catch (Exception e) {
            return List.of();
        }
        return out;
    }

    @Override
    public MiddlewareQueryResult query(MiddlewareConnectRequest request, String expression, int limit) {
        return MiddlewareQueryResult.fail("NATS 管理面只做只读浏览：请在左侧展开 Stream / Subject；"
                + "按位点取历史消息需要消费 JetStream，会移动位点，不在此处提供");
    }

    @Override
    public MiddlewareDocument document(MiddlewareConnectRequest request, String scope, String key) {
        return null;
    }

    /**
     * 构建客户端（未连接）
     *
     * @param request 连接参数
     * @return 客户端
     */
    private NatsClient client(MiddlewareConnectRequest request) {
        NatsClient.Builder builder = NatsClient.builder()
                .url("nats://" + request.host() + ":" + request.port())
                .connectionTimeout(Duration.ofSeconds(3))
                .maxReconnects(1);
        if (StringUtils.isNotBlank(request.username())) {
            builder.credentials(request.username(), request.password());
        }
        return builder.build();
    }

    /**
     * 取最内层异常消息，便于界面直接展示
     *
     * @param e 异常
     * @return 根因文案
     */
    private String rootMessage(Throwable e) {
        Throwable cur = e;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        String message = cur.getMessage();
        return StringUtils.isBlank(message) ? cur.getClass().getSimpleName() : message;
    }
}
