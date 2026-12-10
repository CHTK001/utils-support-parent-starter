package com.chua.common.support.image.filter;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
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
 * {@link ImageFilter} 门户测试：覆盖 SPI 注册的<b>全部</b>滤镜实现。
 *
 * <p>门户口径：调用方只经 {@link ServiceProvider#of(Class)} 取实现、用
 * {@link ImageFilter#converter(BufferedImage)} / {@link ImageFilter#converter(InputStream)} 处理图像，
 * 因此断言全部落在门户入口，不为 50 多个滤镜各自建测试类。</p>
 *
 * <p>契约分两类：</p>
 * <ul>
 *   <li><b>纯 Java 滤镜</b>（绝大多数）——必须能直接处理图像并返回可用结果；</li>
 *   <li><b>依赖外部配置的滤镜</b>（{@code imageclient} 需要注入 ImageClient、
 *       {@code lama} 需要模型、{@code mosaic-art} 需要贴图目录）——可以拒绝处理，
 *       但必须抛带原因的 {@link IllegalStateException}，不能返回 null 或抛 NPE。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.51
 */
class ImageFilterTest {

    /**
     * 依赖外部配置、无法在无参构造下直接出图的实现（名字为大写 SPI 键）。
     */
    private static final Set<String> CONFIG_REQUIRED = Set.of("IMAGECLIENT", "LAMA", "MOSAIC-ART");

    /**
     * 生成 48x48 渐变图，避免纯色导致某些滤镜的邻域算法退化。
     *
     * @return 测试图
     */
    private static BufferedImage gradient() {
        BufferedImage src = new BufferedImage(48, 48, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 48; y++) {
            for (int x = 0; x < 48; x++) {
                int r = (x * 5) % 256;
                int g = (y * 5) % 256;
                int b = ((x + y) * 3) % 256;
                src.setRGB(x, y, (r << 16) | (g << 8) | b);
            }
        }
        return src;
    }

    /**
     * 注册表完整性：所有登记的实现都必须能实例化、名字唯一、按名可取。
     *
     * <p>回归点：曾有实现被注册却缺少无参构造，{@code list()} 因此塞入 null 值，
     * 调用方遍历时抛 NPE。</p>
     */
    @Test
    void registryExposesInstantiableFiltersWithUniqueNames() {
        ServiceProvider<ImageFilter> provider = ServiceProvider.of(ImageFilter.class);
        Map<String, ImageFilter> all = provider.list();

        assertTrue(all.size() >= 50, "至少应注册 50 个滤镜，实际 " + all.size());
        assertFalse(all.containsValue(null), "list() 不得包含 null 实例，实际键集 " + all.keySet());
        assertFalse(all.containsKey("LOGOWATER"),
                "需要水印图的 LogoWaterImageFilter 不应注册到 SPI（只能直接 new）");

        Set<String> seen = new HashSet<>();
        for (Map.Entry<String, ImageFilter> entry : all.entrySet()) {
            assertNotNull(entry.getValue(), "实现不得为 null: " + entry.getKey());
            assertTrue(seen.add(entry.getKey()), "SPI 键不得重复: " + entry.getKey());
            assertFalse(entry.getKey().isBlank(), "SPI 键不得为空白");
        }

        Set<String> names = provider.getExtensions();
        assertTrue(names.size() >= all.size(), "getExtensions 应覆盖 list 的全部键");
        ImageFilter byName = provider.getExtension("gray");
        assertNotNull(byName, "按名取 gray 必须命中");
    }

    /**
     * 全部实现必须「要么出图、要么显式说明缺什么」：不允许返回 null、不允许 NPE。
     */
    @Test
    void everyFilterConvertsOrFailsExplicitly() {
        Map<String, ImageFilter> all = ServiceProvider.of(ImageFilter.class).list();
        BufferedImage src = gradient();

        List<String> succeeded = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        for (Map.Entry<String, ImageFilter> entry : all.entrySet()) {
            String name = entry.getKey();
            try {
                BufferedImage out = entry.getValue().converter(src);
                assertNotNull(out, "滤镜不得返回 null: " + name);
                assertTrue(out.getWidth() > 0 && out.getHeight() > 0,
                        "输出尺寸必须为正: " + name + " " + out.getWidth() + "x" + out.getHeight());
                succeeded.add(name);
            } catch (Throwable t) {
                assertFalse(t instanceof NullPointerException,
                        "滤镜不得抛 NPE（应显式说明缺少什么）: " + name + " -> " + t);
                assertTrue(t instanceof IllegalStateException,
                        "配置缺失必须抛 IllegalStateException: " + name + " -> " + t.getClass().getName());
                assertNotNull(t.getMessage(), "失败必须带原因: " + name);
                assertFalse(t.getMessage().isBlank(), "失败原因不得为空白: " + name);
                failures.add(name);
            }
        }

        assertTrue(succeeded.size() >= 45,
                "绝大多数滤镜是纯 Java 实现，应可直接出图，实际成功 " + succeeded.size() + " 个: " + succeeded);
        assertEquals(CONFIG_REQUIRED, new HashSet<>(failures),
                "只有依赖外部配置的实现可以拒绝，实际失败: " + failures);
    }

    /**
     * 依赖外部配置的实现必须指名缺什么，便于调用方排查。
     */
    @Test
    void configRequiredFiltersExplainWhatIsMissing() {
        ServiceProvider<ImageFilter> provider = ServiceProvider.of(ImageFilter.class);
        BufferedImage src = gradient();

        IllegaStateCheck imageClient = assertExplicitFailure(provider.getExtension("imageclient"), src);
        assertTrue(imageClient.message.contains("ImageClient"),
                "应说明需要 ImageClient，实际: " + imageClient.message);

        IllegaStateCheck lama = assertExplicitFailure(provider.getExtension("lama"), src);
        assertTrue(lama.message.contains("未初始化") || lama.message.contains("模型"),
                "应说明引擎未初始化/缺少模型，实际: " + lama.message);

        IllegaStateCheck mosaicArt = assertExplicitFailure(provider.getExtension("mosaic-art"), src);
        assertTrue(mosaicArt.message.contains("tileDirectory"),
                "应说明需要贴图目录，实际: " + mosaicArt.message);
    }

    /**
     * 图像格式开关：设置什么就返回什么，未设置时为空。
     */
    @Test
    void imageFormatIsStoredAndReturned() {
        ImageFilter filter = ServiceProvider.of(ImageFilter.class).getExtension("gray");
        assertNotNull(filter);
        assertNull(filter.getImageFormat(), "未设置时应为空");
        assertEquals("png", filter.getImageFormat("png"));
        assertEquals("png", filter.getImageFormat());
        filter.getImageFormat("jpg");
        assertEquals("jpg", filter.getImageFormat());
    }

    /**
     * 流式入口：按设置的格式编码，结果必须能被 ImageIO 重新读回且尺寸不变。
     *
     * @throws Exception 编解码异常
     */
    @Test
    void streamConverterWritesReadableImage() throws Exception {
        ImageFilter filter = ServiceProvider.of(ImageFilter.class).getExtension("grayscale");
        assertNotNull(filter);
        filter.getImageFormat("png");

        ImageFilter noFormat = ServiceProvider.of(ImageFilter.class).getExtension("negative");
        assertNotNull(noFormat);

        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        ImageIO.write(gradient(), "png", raw);
        byte[] sourceBytes = raw.toByteArray();

        try (InputStream in = new ByteArrayInputStream(sourceBytes);
             OutputStream out = filter.converter(in)) {
            assertNotNull(out, "流式转换不得返回 null");
            byte[] converted = ((ByteArrayOutputStream) out).toByteArray();
            assertTrue(converted.length > 0, "转换结果不得为空");
            BufferedImage reread = ImageIO.read(new ByteArrayInputStream(converted));
            assertNotNull(reread, "转换结果必须是可解码图像");
            assertEquals(48, reread.getWidth());
            assertEquals(48, reread.getHeight());
        }
    }

    /**
     * 断言实现以 IllegalStateException 显式失败。
     *
     * @param filter 待测实现
     * @param src    输入图
     * @return 失败信息
     */
    private static IllegaStateCheck assertExplicitFailure(ImageFilter filter, BufferedImage src) {
        assertNotNull(filter, "该实现必须仍在 SPI 中（只是拒绝无配置调用）");
        try {
            filter.converter(src);
        } catch (IllegalStateException e) {
            assertNotNull(e.getMessage());
            return new IllegaStateCheck(e.getMessage());
        } catch (Throwable t) {
            throw new AssertionError("必须抛 IllegalStateException，实际 " + t.getClass().getName(), t);
        }
        throw new AssertionError("缺少外部配置时必须拒绝处理，而不是静默返回结果");
    }

    /**
     * 失败信息载体。
     */
    private static final class IllegaStateCheck {

        /**
         * 异常信息。
         */
        private final String message;

        private IllegaStateCheck(String message) {
            this.message = message;
        }
    }
}
