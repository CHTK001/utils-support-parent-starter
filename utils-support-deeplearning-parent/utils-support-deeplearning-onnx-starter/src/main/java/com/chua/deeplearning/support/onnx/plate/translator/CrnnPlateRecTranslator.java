package com.chua.deeplearning.support.onnx.plate.translator;

import com.chua.common.support.collection.wrap.Wraps;
import ai.djl.modality.cv.Image;
import ai.djl.modality.cv.util.NDImageUtils;
import ai.djl.ndarray.NDArray;
import ai.djl.ndarray.NDList;
import ai.djl.ndarray.NDManager;
import ai.djl.ndarray.types.DataType;
import ai.djl.translate.Batchifier;
import ai.djl.translate.Translator;
import ai.djl.translate.TranslatorContext;
import com.chua.deeplearning.support.plate.PlateResult;
import java.util.List;
import com.chua.common.support.utils.StringUtils;


/**
 * CRNN              Translator
 * <p>
 * smartjavaAI     crnn铭牌rectranslator
 *
 * </p>
 *
 * @author CH
 * @since 2025-01-20
 */
public class CrnnPlateRecTranslator implements Translator<Image, PlateResult> {

    /**
     * 车牌字符表（与 open-anpr CRNN 输出一一对应）。
     *
     * <p>下标 0 = CTC blank；1..31 为省级简称；32..41 为特种车牌字符；
     * 42..51 为数字 0-9；52..75 为字母（跳过 I、O，避免与 1、0 混淆）；
     * 76..77 为「险」「品」（新能源/警用等扩展字符）。顺序与模型 softmax 下标绑定，
     * 改动即错位，必须与权重导出一致。</p>
     */
    private static final String PLATE_NAME =
            "#京沪津渝冀晋蒙辽吉黑苏浙皖闽赣鲁豫鄂湘粤桂琼川贵云藏陕甘青宁新" +
            "学警港澳挂使领民航危0123456789ABCDEFGHJKLMNPQRSTUVWXYZ险品";

    /**
     * 车牌颜色数组（模型输出 5 类）。
     */
    private static final String[] PLATE_COLORS = {"黑色", "蓝色", "绿色", "白色", "黄色"};
    /**
     * 均值数组
    */
    private static final float MEAN = 0.588f;
    /**
     * 标准差数组
    */
    private static final float STD = 0.193f;
    /**
     * 输入宽度
    */
    private static final int INPUT_W = 168;
    /**
     * 输入高度
    */
    private static final int INPUT_H = 48;
    /**
     * 省级简称
    */
    private static final String PROVINCES =
            "京沪津渝冀晋蒙辽吉黑苏浙皖闽赣鲁豫鄂湘粤桂琼川贵云藏陕甘青宁新";

    /**
     * 处理输入
    */
    @Override
    public NDList processInput(TranslatorContext ctx, Image input) {
        NDManager manager = ctx.getNDManager();

        // Resize to (168, 48)
        NDArray array = input.toNDArray(manager, Image.Flag.COLOR);
        array = NDImageUtils.resize(array, INPUT_W, INPUT_H);

        // Normalize
        array = array.toType(DataType.FLOAT32, false)
                .div(255f)
                .sub(MEAN)
                .div(STD);

        // HWC -> CHW
        array = array.transpose(2, 0, 1);
        array = array.expandDims(0);

        return new NDList(array);
    }

    /**
     * 处理输出
    */
    @Override
    public PlateResult processOutput(TranslatorContext ctx, NDList list) {
 // 铭牌 logits + color logits
        // (0);  // shape: [1, T, num_classes]
        NDArray plateOutput = list.getFirst();  // shape: [1, T, num_classes]
        // ull;  // shape: [1, num_colors]
        NDArray colorOutput = list.size() > 1 ? list.get(1) : null;

        int[] plateIdx = plateOutput.argMax(-1)
                .toType(DataType.INT32, false)
                .toIntArray();

        String plateNo = decodePlate(plateIdx);
        String plateColor = "      ";

        if (colorOutput != null && !colorOutput.isEmpty()) {
            int colorIdx = colorOutput.argMax(1).toType(DataType.INT32, false).toIntArray()[0];
            if (colorIdx >= 0 && colorIdx < PLATE_COLORS.length) {
                plateColor = PLATE_COLORS[colorIdx];
            }
        }

        plateNo = normalizePlateText(plateNo);
        return new PlateResult(plateNo, plateColor);
    }

    /**
     * 解码铭牌
     *
     * @param preds preds
     * @return decode铭牌的结果
     */
    private String decodePlate(int[] preds) {
        int pre = 0;
        List<Integer> newPreds = Wraps.list();
        for (int idx : preds) {
            if (idx != 0 && idx != pre) {
                newPreds.add(idx);
            }
            pre = idx;
        }

        StringBuilder sb = new StringBuilder();
        for (int i : newPreds) {
            if (i >= 0 && i < PLATE_NAME.length()) {
                sb.append(PLATE_NAME.charAt(i));
            }
        }
        return sb.toString();
    }

    /**
     * normalize铭牌文本
     *
     * @param raw raw
     * @return normalize铭牌文本的结果
     */
    private String normalizePlateText(String raw) {
        if (StringUtils.isBlank(raw)) {
            return "";
        }

        String cleaned = raw.replaceAll("[^\\u4e00-\\u9fa5A-Z0-9]", "");
        if (cleaned.isBlank()) {
            return "";
        }

        int provinceIndex = findProvinceIndex(cleaned);
        if (provinceIndex > 0) {
            cleaned = cleaned.substring(provinceIndex);
        }

        // 去掉重复的省级简称（模型偶发连续两次命中同一省）
        if (cleaned.length() >= 2 && cleaned.charAt(0) == cleaned.charAt(1) && isProvince(cleaned.charAt(0))) {
            cleaned = cleaned.substring(1);
        }

        // 车牌以省级简称开头时，保留首位（曾误删使/领/警/学等特种车牌的首字）
        if (!cleaned.isEmpty() && !isProvince(cleaned.charAt(0))) {
            int firstProvince = findProvinceIndex(cleaned);
            if (firstProvince >= 0) {
                cleaned = cleaned.substring(firstProvince);
            }
        }

        if (cleaned.length() > 8) {
            cleaned = cleaned.substring(0, 8);
        }
        return cleaned;
    }

    /**
     * 查找province索引
     *
     * @param text 文本
     * @return findprovince索引的结果
     */
    private int findProvinceIndex(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (isProvince(text.charAt(i))) {
                return i;
            }
        }
        return -1;
    }

    /**
     * 是否Province
     *
     * @param c c
     * @return 是否province的结果
     */
    private boolean isProvince(char c) {
        return PROVINCES.indexOf(c) >= 0;
    }

    /**
     * 获取Batchifier
    */
    @Override
    public Batchifier getBatchifier() {
        return null;
    }
}


