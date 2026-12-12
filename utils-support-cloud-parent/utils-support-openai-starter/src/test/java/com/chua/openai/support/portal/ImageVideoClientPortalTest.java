package com.chua.openai.support.portal;

import com.chua.common.support.ai.image.ImageClient;
import com.chua.common.support.ai.video.VideoClient;
import com.chua.common.support.ai.video.VideoResponse;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ImageClient} 与 {@link VideoClient} 门户真跑测试
 * （落在 openai-starter 自身 classpath）。
 *
 * <p>只经门户入口验证：SPI 注册表（仅 openai-starter 的实现族）、带参取用形态、
 * 未知 provider 显式不可用、异步任务在同步实现上的显式拒绝、远端不可达必抛异常，
 * 以及经本地 HttpServer 桩的真实 HTTP 链路：图片 {@code b64_json} 解码为
 * {@link BufferedImage}（不依赖外链下载）、视频创建取任务号 + 标准路径轮询收敛。</p>
 *
 * <p><b>未实测</b>：真实生图/生视频上游（需要有效凭据与外网）；Agnes 非标准轮询路径。</p>
 */
class ImageVideoClientPortalTest {

    /** 桩生成的 2x2 PNG 的 b64_json（真实可解码像素）。 */
    private static String samplePngBase64() throws Exception {
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return Base64.getEncoder().encodeToString(out.toByteArray());
    }

    /**
     * Image 门户必须注册的 provider 名（openai-starter 的实现族）。
     */
    private static final Set<String> EXPECTED_IMAGE = Set.of(
            "GITEE", "GITHUB", "OPENAI", "SENSETIME", "SILICONFLOW");

    /**
     * Video 门户必须注册的 provider 名（openai-starter 的实现族）。
     */
    private static final Set<String> EXPECTED_VIDEO = Set.of("AGNES", "OPENAI");

    /**
     * 图片注册表完整包含本模块 5 个别名、名称非空、带参可取
     * （common 自带 pooled 等实现，注册表总数大于别名数属预期）。
     */
    @Test
    void imageSpiCatalogRegistersEveryProvider() {
        ServiceProvider<ImageClient> provider = ServiceProvider.of(ImageClient.class);
        Set<String> names = provider.getExtensions();
        Set<String> missing = new java.util.HashSet<>(EXPECTED_IMAGE);
        missing.removeAll(names);
        assertTrue(missing.isEmpty(), "缺少注册名: " + missing + "，实际: " + names);
        for (String name : names) {
            if (EXPECTED_IMAGE.contains(name)) {
                assertNull(provider.getExtension(name), "带参实现不得用无参 getExtension: " + name);
                assertNotNull(provider.getNewExtension(name,
                        com.chua.common.support.ai.image.ImageClientSetting.builder()
                                .provider(name.toLowerCase()).appKey("portal-test-key").build()),
                        "getNewExtension 必须能创建: " + name);
            } else {
                // common 自带 pooled 实现构造形态为 (provider, setting) 双参，
                // 不强制本模块的取用形态，只断言其在注册表中且能映射到实现类。
                assertNotNull(provider.listType().get(name), "缺少实现类映射: " + name);
            }
        }
    }

    /**
     * 视频注册表完整、名称非空、带参可取。
     */
    @Test
    void videoSpiCatalogRegistersEveryProvider() {
        ServiceProvider<VideoClient> provider = ServiceProvider.of(VideoClient.class);
        Set<String> names = provider.getExtensions();
        assertEquals(2, names.size(), "视频 provider 注册数: " + names);
        Set<String> missing = new java.util.HashSet<>(EXPECTED_VIDEO);
        missing.removeAll(names);
        assertTrue(missing.isEmpty(), "缺少注册名: " + missing + "，实际: " + names);
        for (String name : names) {
            if (EXPECTED_VIDEO.contains(name)) {
                assertNull(provider.getExtension(name), "带参实现不得用无参 getExtension: " + name);
            }
            assertNotNull(provider.getNewExtension(name,
                    com.chua.common.support.ai.video.VideoClientSetting.builder()
                            .provider(name.toLowerCase()).appKey("portal-test-key").build()),
                    "getNewExtension 必须能创建: " + name);
        }
    }

    /**
     * 两门户未知 provider 必须显式返回 null。
     */
    @Test
    void unknownProvidersAreExplicitlyUnavailable() {
        assertNull(ImageClient.create("__no_such_provider__", "k"));
        assertNull(VideoClient.create("__no_such_provider__", "k"));
    }

    /**
     * 图片同步实现对异步任务必须显式拒绝（且不发任何请求）。
     */
    @Test
    void imageAsyncTaskIsExplicitlyRejected() {
        ImageClient client = ImageClient.create("openai", "k");
        assertNotNull(client);
        assertThrows(UnsupportedOperationException.class, () -> client.createTask("prompt"));
        assertThrows(UnsupportedOperationException.class, () -> client.queryTask("task-1"));
    }

    /**
     * 图片远端不可达必须抛异常，绝不能返回空图冒充成功。
     */
    @Test
    void imageUnreachableEndpointFailsExplicitly() {
        ImageClient client = ImageClient.create("openai", "k", "http://127.0.0.1:1");
        assertNotNull(client);
        assertThrows(RuntimeException.class, () -> client.generate("一只猫"));
    }

    /**
     * 真实 HTTP 链路（图片）：桩以 b64_json 回图，客户端解码为真实像素图，
     * 请求路径/请求体/认证头与结论一并断言。
     */
    @Test
    void imageOverStubServerDecodesB64Json() throws Exception {
        String response = "{\"data\":[{\"b64_json\":\"" + samplePngBase64() + "\"}]}";
        try (OpenAiPortalStubServer stub = new OpenAiPortalStubServer()
                .on("/v1/images/generations", response)) {
            String baseUrl = stub.start();
            ImageClient client = ImageClient.create(
                    com.chua.common.support.ai.image.ImageClientSetting.builder()
                            .provider("openai").appKey("portal-test-key").baseUrl(baseUrl).build());
            assertNotNull(client);
            BufferedImage image = client.generate("一只猫");
            assertEquals("/v1/images/generations", stub.firstPath());
            assertEquals("Bearer portal-test-key", stub.firstAuth());
            assertTrue(stub.allBodies().contains("一只猫"), "请求体必须含提示词: " + stub.allBodies());
            assertEquals(2, image.getWidth(), "图片宽度必须保真");
            assertEquals(2, image.getHeight(), "图片高度必须保真");
        }
    }

    /**
     * 真实 HTTP 链路（视频）：创建取任务号 + 标准路径轮询终态收敛。
     */
    @Test
    void videoOverStubServerConvergesTaskLifecycle() throws Exception {
        try (OpenAiPortalStubServer stub = new OpenAiPortalStubServer()
                .on("/v1/videos", "{\"id\":\"video-portal-1\"}")
                .on("/v1/videos/video-portal-1",
                        "{\"id\":\"video-portal-1\",\"status\":\"completed\",\"progress\":100,"
                                + "\"seconds\":5,\"url\":\"http://127.0.0.1:1/out.mp4\"}")) {
            String baseUrl = stub.start();
            VideoClient client = VideoClient.create(
                    com.chua.common.support.ai.video.VideoClientSetting.builder()
                            .provider("openai").appKey("portal-test-key").baseUrl(baseUrl).build());
            assertNotNull(client);

            String taskId = client.createTask("一只博美在草地上奔跑");
            assertEquals("video-portal-1", taskId, "任务号必须取响应 id");
            assertTrue(stub.hit("/v1/videos"), "必须命中创建路径: " + stub.paths());
            assertTrue(stub.allBodies().contains("一只博美在草地上奔跑"),
                    "请求体必须含提示词: " + stub.allBodies());
            assertEquals("Bearer portal-test-key", stub.firstAuth());

            VideoResponse response = client.queryTask(taskId);
            assertTrue(stub.hit("/v1/videos/video-portal-1"), "必须命中标准轮询路径: " + stub.paths());
            assertEquals(VideoResponse.Status.SUCCESS, response.getStatus(), "终态必须收敛为 SUCCESS");
            assertEquals("http://127.0.0.1:1/out.mp4", response.getVideoUrl(), "产物 URL 必须回读");
            assertEquals(100, response.getProgress(), "进度必须回读");
        }
    }

    /**
     * 视频远端不可达：创建必抛异常（不伪造任务号），已下单的查询必收敛为 FAILED（不假成功）。
     */
    @Test
    void videoUnreachableEndpointFailsExplicitly() {
        VideoClient client = VideoClient.create("openai", "k", "http://127.0.0.1:1");
        assertNotNull(client);
        assertThrows(RuntimeException.class, () -> client.createTask("一只猫"));
        VideoResponse response = client.queryTask("video-portal-1");
        assertEquals(VideoResponse.Status.FAILED, response.getStatus(), "查不到必须收敛为 FAILED 而非假成功");
        assertNotNull(response.getErrorMessage(), "失败原因必须可读");
    }
}
