package com.chua.deeplearning.support.onnx.face;

import ai.djl.modality.cv.Image;
import ai.djl.modality.cv.output.BoundingBox;
import ai.djl.modality.cv.output.DetectedObjects;
import ai.djl.modality.cv.output.Rectangle;
import ai.djl.ndarray.NDArray;
import ai.djl.ndarray.NDList;
import ai.djl.ndarray.types.Shape;
import ai.djl.translate.Batchifier;
import ai.djl.translate.Translator;
import ai.djl.translate.TranslatorContext;
import com.chua.common.support.collection.wrap.Wraps;
import com.chua.deeplearning.support.ai.DetectionConfiguration;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.List;

/**
 * cface 人脸检测 Translator（anchor-free 单阶段 + 解耦头，one2one 免 NMS 分支）。
 *
 * <p><b>模型 I/O（实测自 cface v1.001 的 {@code models/det.onnx}）：</b></p>
 * <ul>
 *   <li>输入：{@code images} {@code [1,3,640,640]} float32，RGB，letterbox 补 <b>114</b>，再 /255；</li>
 *   <li>输出：{@code output} {@code [1,5,8400]}——8400 = 80²+40²+20²（stride 8/16/32），
 *       每个候选 5 个值，含义是 <b>640 画布坐标系下的绝对 {@code [x1,y1,x2,y2,score]}</b>，
 *       不是"中心点 + ltrb 偏移"。</li>
 * </ul>
 *
 * <p><b>解码口径不要凭常识猜。</b>该模型四个坐标是绝对角点，若按 YOLO 习惯当成中心点偏移解码，
 * 框会整体放大到离谱尺寸（实测 640 画布上解出 1043×977 的框，超出画布）。此处口径与上游
 * {@code ui/cfacetest/engine.py} 的 {@code Detector.detect} 逐行对齐。</p>
 *
 * <p>坐标回原图：内容区在画布中占 {@code [left, left+newW] × [top, top+newH]}，
 * 因此归一化坐标 = {@code (canvasX - left) / newW}，与 {@code DjlModelTranslator.adaptOutput}
 * （归一化 × 原图宽高）严格互逆。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class CfaceFaceDetectorTranslator implements Translator<Image, DetectedObjects> {

    /** 输入边长。 */
    private static final int INPUT_SIZE = 640;

    /** letterbox 填充灰度（与训练一致，不是 0）。 */
    private static final int PAD_VALUE = 114;

    /** 默认分数阈值（上游 CLI 默认 0.25）。 */
    private static final float DEFAULT_SCORE_THRESHOLD = 0.25f;

    /** 默认 NMS IoU（上游 0.6）。 */
    private static final double DEFAULT_NMS_THRESHOLD = 0.6d;

    /** 单候选通道数。 */
    private static final int CHANNELS = 5;

    /** ctx 附件键：letterbox 几何。 */
    private static final String ATTACHMENT_KEY = "cfaceLetterBox";

    /** 外部阈值覆盖（<=0 表示用默认值）。 */
    private float thresholdOverride = -1f;

    /**
     * 解码后的候选。
     *
     * @param box   归一化矩形
     * @param score 置信度
     */
    private record Candidate(Rectangle box, double score) {
    }

    /**
     * letterbox 几何参数。
     *
     * @param left 内容区左偏移（画布像素）
     * @param top  内容区上偏移（画布像素）
     * @param newW 内容宽度（画布像素）
     * @param newH 内容高度（画布像素）
     */
    private record LetterBoxMeta(int left, int top, int newW, int newH) {
        /**
         * 画布 X → 归一化 X。
         *
         * @param canvasX 画布 X
         * @return 归一化 X
         */
        private float normX(float canvasX) {
            return clamp01((canvasX - left) / newW);
        }

        /**
         * 画布 Y → 归一化 Y。
         *
         * @param canvasY 画布 Y
         * @return 归一化 Y
         */
        private float normY(float canvasY) {
            return clamp01((canvasY - top) / newH);
        }
    }

    /**
     * 默认构造。
     */
    public CfaceFaceDetectorTranslator() {
    }

    /**
     * 带检测配置构造（阈值可被外部覆盖）。
     *
     * @param configuration 检测配置，可空
     */
    public CfaceFaceDetectorTranslator(DetectionConfiguration configuration) {
        this();
        if (null != configuration) {
            float t = configuration.optFloat(DetectionConfiguration.KEY_THRESHOLD, -1f);
            if (t > 0) {
                this.thresholdOverride = t;
            }
        }
    }

    /**
     * 处理输入：letterbox(114) + RGB + /255。
     */
    @Override
    public NDList processInput(TranslatorContext ctx, Image input) {
        BufferedImage src = (BufferedImage) input.getWrappedImage();
        int origW = src.getWidth();
        int origH = src.getHeight();
        float scale = Math.min(INPUT_SIZE / (float) origW, INPUT_SIZE / (float) origH);
        int newW = Math.max(1, Math.round(origW * scale));
        int newH = Math.max(1, Math.round(origH * scale));
        int left = (INPUT_SIZE - newW) / 2;
        int top = (INPUT_SIZE - newH) / 2;

        BufferedImage canvas = new BufferedImage(INPUT_SIZE, INPUT_SIZE, BufferedImage.TYPE_3BYTE_BGR);
        Graphics2D graphics = canvas.createGraphics();
        try {
            graphics.setColor(new java.awt.Color(PAD_VALUE, PAD_VALUE, PAD_VALUE));
            graphics.fillRect(0, 0, INPUT_SIZE, INPUT_SIZE);
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(src, left, top, newW, newH, null);
        } finally {
            graphics.dispose();
        }
        ctx.setAttachment(ATTACHMENT_KEY, new LetterBoxMeta(left, top, newW, newH));

        int[] rgb = canvas.getRGB(0, 0, INPUT_SIZE, INPUT_SIZE, null, 0, INPUT_SIZE);
        int plane = INPUT_SIZE * INPUT_SIZE;
        float[] data = new float[3 * plane];
        for (int i = 0; i < rgb.length; i++) {
            int pixel = rgb[i];
            data[i] = ((pixel >> 16) & 0xff) / 255f;
            data[i + plane] = ((pixel >> 8) & 0xff) / 255f;
            data[i + 2 * plane] = (pixel & 0xff) / 255f;
        }
        NDArray array = ctx.getNDManager().create(data, new Shape(1, 3, INPUT_SIZE, INPUT_SIZE));
        return new NDList(array);
    }

    /**
     * 处理输出：解析 {@code [1,5,8400]} 绝对角点，阈值筛选 + NMS + 归一化。
     */
    @Override
    public DetectedObjects processOutput(TranslatorContext ctx, NDList list) {
        if (list == null || list.isEmpty()) {
            return empty();
        }
        float[] raw = list.singletonOrThrow().toFloatArray();
        int anchors = raw.length / CHANNELS;
        if (anchors <= 0) {
            return empty();
        }
        LetterBoxMeta meta = resolveMeta(ctx);
        float threshold = thresholdOverride > 0 ? thresholdOverride : DEFAULT_SCORE_THRESHOLD;

        List<Candidate> candidates = Wraps.list();
        for (int i = 0; i < anchors; i++) {
            // 输出布局 [1,5,8400]：前 4 个平面是 x1/y1/x2/y2，第 5 个平面才是 score。
            // 分数平面起点 = (CHANNELS-1)*anchors（写成 CHANNELS*anchors 会越界）。
            float score = raw[(CHANNELS - 1) * anchors + i];
            if (score < threshold) {
                continue;
            }
            float x1 = raw[i];
            float y1 = raw[anchors + i];
            float x2 = raw[2 * anchors + i];
            float y2 = raw[3 * anchors + i];
            float nx1 = meta.normX(x1);
            float ny1 = meta.normY(y1);
            float nx2 = meta.normX(x2);
            float ny2 = meta.normY(y2);
            if (nx2 <= nx1 || ny2 <= ny1) {
                continue;
            }
            candidates.add(new Candidate(new Rectangle(nx1, ny1, nx2 - nx1, ny2 - ny1), score));
        }
        candidates.sort((l, r) -> Double.compare(r.score(), l.score()));

        List<String> names = Wraps.list();
        List<Double> probs = Wraps.list();
        List<BoundingBox> boxes = Wraps.list();
        for (Candidate candidate : candidates) {
            boolean keep = true;
            for (BoundingBox kept : boxes) {
                if (kept.getIoU(candidate.box()) > DEFAULT_NMS_THRESHOLD) {
                    keep = false;
                    break;
                }
            }
            if (!keep) {
                continue;
            }
            names.add("face");
            probs.add(candidate.score());
            boxes.add(candidate.box());
        }
        return new DetectedObjects(names, probs, boxes);
    }

    /**
     * 取 letterbox 几何；附件缺失时按"整图铺满"退化。
     *
     * @param ctx 翻译上下文
     * @return 几何参数
     */
    private LetterBoxMeta resolveMeta(TranslatorContext ctx) {
        Object value = ctx.getAttachment(ATTACHMENT_KEY);
        return value instanceof LetterBoxMeta meta ? meta : new LetterBoxMeta(0, 0, INPUT_SIZE, INPUT_SIZE);
    }

    /**
     * 空结果。
     *
     * @return 空检测结果
     */
    private DetectedObjects empty() {
        return new DetectedObjects(Wraps.list(), Wraps.list(), Wraps.list());
    }

    /**
     * 夹到 [0,1]。
     *
     * @param value 原值
     * @return 夹紧值
     */
    private static float clamp01(float value) {
        return Math.max(0f, Math.min(1f, value));
    }

    /**
     * 输入已含 batch 维，禁用 batchifier。
     */
    @Override
    public Batchifier getBatchifier() {
        return null;
    }
}
