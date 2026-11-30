package com.chua.zxing.support.qr.art;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.LuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import com.google.zxing.qrcode.encoder.ByteMatrix;
import com.google.zxing.qrcode.encoder.Encoder;
import com.google.zxing.qrcode.encoder.QRCode;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.HashMap;
import java.util.Map;

/**
 * 轻量艺术二维码渲染器（纯 Java2D，不依赖任何模型）。
 *
 * <p>把目标图片作为画布：二维码暗模块按图片对应区域的平均色绘制成圆点，
 * 亮模块保留底图并叠一层半透明白；四周留白区填白。生成后立即用 ZXing 回读校验，
 * 不通过就加深圆点、放大点径重试，仍不可扫则抛异常，绝不返回扫不出来的图。</p>
 *
 * <p>纠错等级固定为 H（30%），给艺术化留出容错空间。该实现是「样式化 + 底图
 * 透出」，与 ControlNet 的语义融合是两条路线。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public final class ArtQrRenderer {

    /**
     * 默认输出尺寸（像素）。
     */
    public static final int DEFAULT_SIZE = 720;

    /**
     * 静区模块数（二维码规范建议 4）。
     */
    private static final int QUIET_ZONE = 4;

    /**
     * 最大尝试次数。
     */
    private static final int MAX_ATTEMPTS = 4;

    /**
     * 工具类禁止实例化。
     */
    private ArtQrRenderer() {
    }

    /**
     * 渲染艺术二维码。
     *
     * @param content 二维码内容
     * @param target  目标底图，不能为 null
     * @return 可扫描的艺术二维码
     */
    public static BufferedImage render(String content, BufferedImage target) {
        return render(content, target, DEFAULT_SIZE);
    }

    /**
     * 渲染艺术二维码并校验可扫描性。
     *
     * @param content 二维码内容
     * @param target  目标底图
     * @param size    输出边长（像素）
     * @return 可扫描的艺术二维码
     * @throws IllegalArgumentException 内容为空或底图为空
     * @throws IllegalStateException    多次尝试后仍不可扫描
     */
    public static BufferedImage render(String content, BufferedImage target, int size) {
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("二维码内容不能为空");
        }
        if (target == null || target.getWidth() <= 0 || target.getHeight() <= 0) {
            throw new IllegalArgumentException("二维码底图不能为空");
        }
        ByteMatrix matrix = encode(content);
        BufferedImage last = null;
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            // 高版本二维码模块密，底图必须更淡，否则亮模块被染成中灰导致误判
            double paleAlpha = (matrix.getWidth() > 80 ? 0.22d : 0.40d) - 0.05d * attempt;
            int maxLuminance = 70 - 10 * attempt;
            last = draw(matrix, target, Math.max(256, size), paleAlpha, maxLuminance);
            if (verify(last, content)) {
                return last;
            }
        }
        throw new IllegalStateException("艺术二维码生成后不可扫描（已尝试 " + MAX_ATTEMPTS + " 次）");
    }

    /**
     * 校验图片能否解码出指定内容。
     *
     * @param image   图片
     * @param content 期望内容
     * @return true=可扫描且内容一致
     */
    public static boolean verify(BufferedImage image, String content) {
        if (image == null) {
            return false;
        }
        try {
            LuminanceSource source = new ImageLuminanceSource(image);
            BinaryBitmap bitmap = new BinaryBitmap(new HybridBinarizer(source));
            Result result = new QRCodeReader().decode(bitmap);
            return content.equals(result.getText());
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 编码为 QR 矩阵（纠错 H）。
     *
     * @param content 内容
     * @return 矩阵
     */
    private static ByteMatrix encode(String content) {
        try {
            Map<com.google.zxing.EncodeHintType, Object> hints = new HashMap<>(4);
            hints.put(com.google.zxing.EncodeHintType.CHARACTER_SET, "UTF-8");
            hints.put(com.google.zxing.EncodeHintType.MARGIN, 0);
            QRCode qrCode = Encoder.encode(content, ErrorCorrectionLevel.H, hints);
            return qrCode.getMatrix();
        } catch (Exception e) {
            throw new IllegalArgumentException("二维码编码失败: " + e.getMessage(), e);
        }
    }

    /**
     * 绘制一版艺术二维码。
     *
     * @param matrix        二维码矩阵
     * @param target        底图
     * @param size          输出尺寸
     * @param paleAlpha     底图淡化透明度（越低越白）
     * @param maxLuminance  暗模块允许的最大亮度
     * @return 图片
     */
    private static BufferedImage draw(ByteMatrix matrix, BufferedImage target,
                                      int size, double paleAlpha, int maxLuminance) {
        int modules = matrix.getWidth();
        int cells = modules + QUIET_ZONE * 2;
        // 每模块至少 6px：大版本二维码在 720px 下会掉到 3~4px，扫码器读不出来
        int cell = Math.max(6, (int) Math.ceil((double) size / cells));
        int imageSize = cell * cells;
        BufferedImage canvas = new BufferedImage(imageSize, imageSize, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = canvas.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            // 先铺白底，再以低透明度叠底图：亮模块保持接近白色，保证二值化对比度
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, imageSize, imageSize);
            Composite original = g.getComposite();
            g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, (float) paleAlpha));
            g.drawImage(target.getScaledInstance(imageSize, imageSize, Image.SCALE_SMOOTH), 0, 0, null);
            g.setComposite(original);
            // 暗模块：按当前画布平均色取色，压到最大亮度以下，整格圆角填充
            int arc = cell >= 9 ? cell / 3 : 0;
            for (int y = 0; y < modules; y++) {
                for (int x = 0; x < modules; x++) {
                    if (matrix.get(x, y) != 1) {
                        continue;
                    }
                    int px = (x + QUIET_ZONE) * cell;
                    int py = (y + QUIET_ZONE) * cell;
                    Color color = averageColor(canvas, px, py, cell);
                    g.setColor(ensureDark(color, maxLuminance));
                    g.fillRoundRect(px, py, cell, cell, arc, arc);
                }
            }
            // 静区必须纯白：底图不能侵入二维码四周
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, imageSize, cell * QUIET_ZONE);
            g.fillRect(0, imageSize - cell * QUIET_ZONE, imageSize, cell * QUIET_ZONE);
            g.fillRect(0, 0, cell * QUIET_ZONE, imageSize);
            g.fillRect(imageSize - cell * QUIET_ZONE, 0, cell * QUIET_ZONE, imageSize);
        } finally {
            g.dispose();
        }
        return canvas;
    }

    /**
     * 取区域平均色。
     *
     * @param image 图片
     * @param x     起点 x
     * @param y     起点 y
     * @param size  区域边长
     * @return 平均色
     */
    private static Color averageColor(BufferedImage image, int x, int y, int size) {
        long r = 0, g = 0, b = 0;
        int count = 0;
        for (int dy = 0; dy < size; dy++) {
            int py = y + dy;
            if (py < 0 || py >= image.getHeight()) {
                continue;
            }
            for (int dx = 0; dx < size; dx++) {
                int px = x + dx;
                if (px < 0 || px >= image.getWidth()) {
                    continue;
                }
                int rgb = image.getRGB(px, py);
                r += (rgb >> 16) & 0xFF;
                g += (rgb >> 8) & 0xFF;
                b += rgb & 0xFF;
                count++;
            }
        }
        if (count == 0) {
            return Color.BLACK;
        }
        return new Color((int) (r / count), (int) (g / count), (int) (b / count));
    }

    /**
     * 把颜色压到指定亮度以下（保留色相），保证扫码对比度。
     *
     * @param color         原色
     * @param maxLuminance  最大亮度（0~255）
     * @return 压暗后的颜色
     */
    private static Color ensureDark(Color color, int maxLuminance) {
        double luminance = color.getRed() * 0.299d + color.getGreen() * 0.587d + color.getBlue() * 0.114d;
        if (luminance <= maxLuminance) {
            return color;
        }
        double scale = maxLuminance / Math.max(1d, luminance);
        return new Color(
                (int) Math.max(0, Math.min(255, color.getRed() * scale)),
                (int) Math.max(0, Math.min(255, color.getGreen() * scale)),
                (int) Math.max(0, Math.min(255, color.getBlue() * scale)));
    }

    /**
     * BufferedImage 亮度源（避免引入 zxing-javase 依赖）。
     */
    private static final class ImageLuminanceSource extends LuminanceSource {

        /**
         * 像素亮度。
         */
        private final byte[] luminances;

        /**
         * 构造亮度源。
         *
         * @param image 图片
         */
        private ImageLuminanceSource(BufferedImage image) {
            super(image.getWidth(), image.getHeight());
            int width = image.getWidth();
            int height = image.getHeight();
            luminances = new byte[width * height];
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int rgb = image.getRGB(x, y);
                    int r = (rgb >> 16) & 0xFF;
                    int g = (rgb >> 8) & 0xFF;
                    int b = rgb & 0xFF;
                    luminances[y * width + x] = (byte) ((r * 306 + g * 601 + b * 117) >> 10);
                }
            }
        }

        @Override
        public byte[] getRow(int y, byte[] row) {
            int width = getWidth();
            byte[] target = row == null || row.length < width ? new byte[width] : row;
            System.arraycopy(luminances, y * width, target, 0, width);
            return target;
        }

        @Override
        public byte[] getMatrix() {
            return luminances;
        }
    }
}
