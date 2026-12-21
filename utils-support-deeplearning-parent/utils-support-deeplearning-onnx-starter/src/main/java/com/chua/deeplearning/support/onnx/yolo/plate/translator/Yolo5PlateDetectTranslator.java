package com.chua.deeplearning.support.onnx.yolo.plate.translator;

import com.chua.common.support.collection.wrap.Wraps;
import ai.djl.modality.cv.Image;
import ai.djl.modality.cv.output.BoundingBox;
import ai.djl.modality.cv.output.DetectedObjects;
import ai.djl.modality.cv.output.Landmark;
import ai.djl.modality.cv.output.Point;
import ai.djl.modality.cv.output.Rectangle;
import ai.djl.ndarray.NDArray;
import ai.djl.ndarray.NDList;
import ai.djl.ndarray.NDManager;
import ai.djl.ndarray.types.DataType;
import ai.djl.ndarray.types.Shape;
import ai.djl.translate.Batchifier;
import ai.djl.translate.Translator;
import ai.djl.translate.TranslatorContext;
import com.chua.deeplearning.support.utils.LetterBoxUtils;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 车牌检测 Translator（YOLOv5 系列车牌模型，含 open-anpr 的 {@code plate_detect.onnx}）。
 *
 * <p>输入 {@code [1,3,640,640]}：letterbox 等比缩放 + 居中 114 填充，像素归一化到 [0,1]。
 * 输出 {@code [1, N, 13 + C]}（也兼容 {@code [1, 13 + C, N]} 转置形态）：
 * {@code cx, cy, w, h, obj_conf, 8 个关键点, 各分类分数}。
 * 检测框置信度 = {@code obj_conf × max(class scores)}，按 IoU 做 NMS。</p>
 *
 * <p><b>为什么后处理不用 NDArray 的布尔索引</b>：DJL 默认走 Rust 引擎，
 * {@code RsNDArray.booleanMask} 直接抛 {@code UnsupportedOperationException: Not implemented}，
 * 只要模型输出走一遍 {@code dets.get(mask)} 就必崩。这里全部用 Java 数组计算，
 * 任意引擎（Rust / PyTorch / OnnxRuntime）行为一致，也避免了逐算子跨 JNI 的开销。</p>
 *
 * @author CH
 * @since 2025/01/22
 */
@Slf4j
public class Yolo5PlateDetectTranslator implements Translator<Image, DetectedObjects> {

    /**
     * 模型输入边长（640×640）。
     */
    private final int inputSize;

    /**
     * letterbox 填充灰度（与训练一致，114）。
     */
    private static final float PAD_VALUE = 114f;

    /**
     * 检测框保留阈值（最终分数）。
     */
    private final float confThreshold;

    /**
     * NMS 的 IoU 阈值。
     */
    private final float iouThreshold;

    /**
     * 最多保留的框数。
     */
    private final int topK;

    /**
     * 关键点个数（每个点 x/y 两个分量）。
     */
    private static final int KEYPOINT_DIM = 8;

    /**
     * 源图宽（processInput 记录，供坐标还原）。
     */
    private int imageWidth;

    /**
     * 源图高。
     */
    private int imageHeight;

    /**
     * 默认参数：640 输入、0.3 置信度、0.5 IoU、最多 100 框。
     */
    public Yolo5PlateDetectTranslator() {
        this(640, 0.3f, 0.5f, 100);
    }

    /**
     * 由运行参数构造。
     *
     * @param arguments 支持 confThreshold / iouThreshold / topk / inputSize
     */
    public Yolo5PlateDetectTranslator(Map<String, ?> arguments) {
        Map<String, ?> args = arguments == null ? Map.of() : arguments;
        this.confThreshold = floatArg(args, "confThreshold", floatArg(args, "threshold", 0.3f));
        this.iouThreshold = floatArg(args, "iouThreshold", 0.5f);
        this.topK = (int) floatArg(args, "topk", 100);
        this.inputSize = (int) floatArg(args, "inputSize", 640);
    }

    /**
     * 显式参数构造。
     *
     * @param inputSize     输入边长
     * @param confThreshold 置信度阈值
     * @param iouThreshold  IoU 阈值
     * @param topK          最大保留框数
     */
    public Yolo5PlateDetectTranslator(int inputSize, float confThreshold, float iouThreshold, int topK) {
        this.inputSize = inputSize > 0 ? inputSize : 640;
        this.confThreshold = confThreshold > 0 ? confThreshold : 0.3f;
        this.iouThreshold = iouThreshold > 0 ? iouThreshold : 0.5f;
        this.topK = topK > 0 ? topK : 100;
    }

    /**
     * 读取可选浮点参数。
     */
    private static float floatArg(Map<String, ?> args, String key, float fallback) {
        Object value = args.get(key);
        if (value == null) {
            return fallback;
        }
        try {
            return Float.parseFloat(String.valueOf(value));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /**
     * 输入：letterbox 缩放填充后直接拼 CHW 浮点数组（不经 NDArray 算子，规避 Rust 引擎限制）。
     */
    @Override
    public NDList processInput(TranslatorContext ctx, Image input) {
        NDManager manager = ctx.getNDManager();
        int srcW = input.getWidth();
        int srcH = input.getHeight();
        this.imageWidth = srcW;
        this.imageHeight = srcH;

        float scale = Math.min(inputSize / (float) srcW, inputSize / (float) srcH);
        int newW = Math.max(1, Math.round(srcW * scale));
        int newH = Math.max(1, Math.round(srcH * scale));
        int padLeft = (inputSize - newW) / 2;
        int padTop = (inputSize - newH) / 2;

        var letterBoxResult = LetterBoxUtils.letterbox(manager, toHwc01(manager, input), inputSize, inputSize,
                PAD_VALUE, LetterBoxUtils.PaddingPosition.CENTER);
        ctx.setAttachment("letterBoxResult", letterBoxResult);
        // letterbox 返回 HWC [0,1]，这里转成 CHW 并加 batch 维
        NDArray chw = hwcToChw(manager, letterBoxResult.image);
        return new NDList(chw);
    }

    /**
     * 后处理：纯数组实现（不依赖 NDArray 布尔索引）。
     */
    @Override
    public DetectedObjects processOutput(TranslatorContext ctx, NDList list) {
        var letterBoxResult = (LetterBoxUtils.ResizeResult) ctx.getAttachment("letterBoxResult");
        NDArray output = list.singletonOrThrow();
        long[] shape = output.getShape().getShape();
        if (shape.length != 3) {
            throw new IllegalStateException("车牌检测输出维度不合法: " + output.getShape());
        }

        float[] data = output.toType(DataType.FLOAT32, false).toFloatArray();
        long d1 = shape[1];
        long d2 = shape[2];
        // 判断是 [N, F] 还是 [F, N]：特征维一般远小于候选框数
        boolean transposed = d1 < d2;
        int numBoxes = (int) (transposed ? d2 : d1);
        int features = (int) (transposed ? d1 : d2);
        if (features < 13 + 1) {
            throw new IllegalStateException("车牌检测输出特征数不足: " + features);
        }
        int classCount = features - 13;
        float scale = letterBoxResult.r;
        int padLeft = letterBoxResult.left;
        int padTop = letterBoxResult.top;

        List<Candidate> candidates = new ArrayList<>();
        for (int i = 0; i < numBoxes; i++) {
            float obj = val(data, i, 4, transposed, numBoxes, features);
            float best = Float.NEGATIVE_INFINITY;
            int bestIdx = 0;
            for (int c = 0; c < classCount; c++) {
                float score = val(data, i, 13 + c, transposed, numBoxes, features);
                if (score > best) {
                    best = score;
                    bestIdx = c;
                }
            }
            float score = obj * best;
            if (!(score >= confThreshold)) {
                continue;
            }
            float cx = val(data, i, 0, transposed, numBoxes, features);
            float cy = val(data, i, 1, transposed, numBoxes, features);
            float w = val(data, i, 2, transposed, numBoxes, features);
            float h = val(data, i, 3, transposed, numBoxes, features);
            // letterbox 像素坐标 → 原图像素坐标
            float x1 = (cx - w / 2f - padLeft) / scale;
            float y1 = (cy - h / 2f - padTop) / scale;
            float x2 = (cx + w / 2f - padLeft) / scale;
            float y2 = (cy + h / 2f - padTop) / scale;
            float[] points = new float[KEYPOINT_DIM];
            for (int k = 0; k < KEYPOINT_DIM; k++) {
                points[k] = (val(data, i, 5 + k, transposed, numBoxes, features) - (k % 2 == 0 ? padLeft : padTop))
                        / scale;
            }
            candidates.add(new Candidate(clamp(x1, imageWidth), clamp(y1, imageHeight),
                    clamp(x2, imageWidth), clamp(y2, imageHeight), score, bestIdx, points));
        }

        List<Candidate> kept = nms(candidates, iouThreshold, topK);
        List<String> classNames = Wraps.list();
        List<Double> probabilities = Wraps.list();
        List<BoundingBox> boundingBoxes = Wraps.list();
        for (Candidate c : kept) {
            double x = c.x1 / (double) imageWidth;
            double y = c.y1 / (double) imageHeight;
            double w = Math.max(0, c.x2 - c.x1) / (double) imageWidth;
            double h = Math.max(0, c.y2 - c.y1) / (double) imageHeight;
            List<Point> path = Wraps.list();
            for (int k = 0; k + 1 < KEYPOINT_DIM; k += 2) {
                path.add(new Point(c.points[k] / (double) imageWidth, c.points[k + 1] / (double) imageHeight));
            }
            BoundingBox box = path.isEmpty()
                    ? new Rectangle(x, y, w, h)
                    : new Landmark(x, y, w, h, path);
            classNames.add(c.classIdx == 0 ? "single" : "double");
            probabilities.add((double) c.score);
            boundingBoxes.add(box);
        }
        return new DetectedObjects(classNames, probabilities, boundingBoxes);
    }

    /**
     * 读取第 boxIdx 个候选的第 featureIdx 个特征，自动适配两种输出布局。
     */
    private static float val(float[] data, int boxIdx, int featureIdx,
                             boolean transposed, int numBoxes, int features) {
        return transposed ? data[featureIdx * numBoxes + boxIdx] : data[boxIdx * features + featureIdx];
    }

    /**
     * 坐标截断到图像范围内。
     */
    private static float clamp(float value, int max) {
        return Math.max(0f, Math.min(max, value));
    }

    /**
     * 贪心 NMS（按分数降序）。
     */
    private static List<Candidate> nms(List<Candidate> candidates, float iouThreshold, int topK) {
        candidates.sort(Comparator.comparingDouble((Candidate c) -> c.score).reversed());
        List<Candidate> keep = new ArrayList<>();
        boolean[] removed = new boolean[candidates.size()];
        for (int i = 0; i < candidates.size() && keep.size() < topK; i++) {
            if (removed[i]) {
                continue;
            }
            Candidate current = candidates.get(i);
            keep.add(current);
            for (int j = i + 1; j < candidates.size(); j++) {
                if (removed[j]) {
                    continue;
                }
                if (iou(current, candidates.get(j)) > iouThreshold) {
                    removed[j] = true;
                }
            }
        }
        return keep;
    }

    /**
     * 计算两个框的 IoU。
     */
    private static float iou(Candidate a, Candidate b) {
        float x1 = Math.max(a.x1, b.x1);
        float y1 = Math.max(a.y1, b.y1);
        float x2 = Math.min(a.x2, b.x2);
        float y2 = Math.min(a.y2, b.y2);
        float inter = Math.max(0, x2 - x1) * Math.max(0, y2 - y1);
        float areaA = Math.max(0, a.x2 - a.x1) * Math.max(0, a.y2 - a.y1);
        float areaB = Math.max(0, b.x2 - b.x1) * Math.max(0, b.y2 - b.y1);
        float union = areaA + areaB - inter;
        return union <= 0 ? 0f : inter / union;
    }

    /**
     * DJL Image → HWC float32（[0,1]）。
     */
    private static NDArray toHwc01(NDManager manager, Image input) {
        NDArray hwc = input.toNDArray(manager, Image.Flag.COLOR);
        Shape shape = hwc.getShape();
        int height = (int) shape.get(0);
        int width = (int) shape.get(1);
        int channels = (int) shape.get(2);
        float[] source = hwc.toType(DataType.FLOAT32, false).toFloatArray();
        float[] out = new float[source.length];
        boolean swapRb = BGR_ORDER;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int base = (y * width + x) * channels;
                if (swapRb && channels >= 3) {
                    out[base] = source[base + 2] / 255f;
                    out[base + 1] = source[base + 1] / 255f;
                    out[base + 2] = source[base] / 255f;
                } else {
                    for (int c = 0; c < channels; c++) {
                        out[base + c] = source[base + c] / 255f;
                    }
                }
            }
        }
        return manager.create(out, new Shape(height, width, channels));
    }

    /**
     * 模型期望的通道序是否为 BGR（open-anpr 训练链路即 {@code swapRB=true}）。
     *
     * <p>默认 RGB；置 {@code -Dopenanpr.detect.bgr=true} 切到 BGR，供通道顺序 A/B 对照。</p>
     */
    private static final boolean BGR_ORDER = Boolean.parseBoolean(System.getProperty("openanpr.detect.bgr", "false"));

    /**
     * HWC → CHW 并加 batch 维。
     */
    private static NDArray hwcToChw(NDManager manager, NDArray hwc) {
        Shape shape = hwc.getShape();
        int height = (int) shape.get(0);
        int width = (int) shape.get(1);
        int channels = (int) shape.get(2);
        float[] source = hwc.toType(DataType.FLOAT32, false).toFloatArray();
        int planeSize = height * width;
        float[] chw = new float[channels * planeSize];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int hwOffset = y * width + x;
                int srcOffset = hwOffset * channels;
                for (int c = 0; c < channels; c++) {
                    chw[c * planeSize + hwOffset] = source[srcOffset + c];
                }
            }
        }
        return manager.create(chw, new Shape(1, channels, height, width));
    }

    /**
     * 批次策略：单图推理。
     */
    @Override
    public Batchifier getBatchifier() {
        return null;
    }

    /**
     * 单个候选框。
     */
    private static final class Candidate {
        /** 左上角 x（原图像素）。 */
        private final float x1;
        /** 左上角 y。 */
        private final float y1;
        /** 右下角 x。 */
        private final float x2;
        /** 右下角 y。 */
        private final float y2;
        /** 最终置信度。 */
        private final float score;
        /** 分类下标（0=单层，1=双层）。 */
        private final int classIdx;
        /** 关键点（原图像素，x/y 交替）。 */
        private final float[] points;

        private Candidate(float x1, float y1, float x2, float y2, float score, int classIdx, float[] points) {
            this.x1 = Math.min(x1, x2);
            this.y1 = Math.min(y1, y2);
            this.x2 = Math.max(x1, x2);
            this.y2 = Math.max(y1, y2);
            this.score = score;
            this.classIdx = classIdx;
            this.points = points;
        }
    }
}
