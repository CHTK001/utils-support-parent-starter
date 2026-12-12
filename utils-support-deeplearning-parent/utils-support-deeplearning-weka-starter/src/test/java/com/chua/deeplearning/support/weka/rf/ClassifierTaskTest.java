package com.chua.deeplearning.support.weka.rf;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.task.classifier.ClassifierTask;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ClassifierTask} 门户测试：Weka 随机森林真实训练、预测与评估。
 *
 * <p>门户入口 = SPI 按名取 {@code weka-random-forest} 实现后
 * {@code train(labelColumn, samples)} 得模型，再经契约
 * {@code predict/evaluate} 消费（不直接用实现内部类型）。
 * 样本为 20 行线性可分数据（pos 高值/neg 低值），断言：注册表、
 * 训练后正类探针预测为 pos 且置信度不低于 0.9、交叉验证准确率 100%
 * 且 Kappa 为 1、空样本训练显式拒绝。类路径需 weka-stable + bounce
 * （缺 bounce 时 SPI 实例化被吞、注册表为空，探针实测）。</p>
 */
class ClassifierTaskTest {

    private static List<Map<String, Object>> samples() {
        List<Map<String, Object>> samples = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            Map<String, Object> pos = new LinkedHashMap<>();
            pos.put("f1", 90 + i);
            pos.put("f2", 80 + i);
            pos.put("label", "pos");
            samples.add(pos);
            Map<String, Object> neg = new LinkedHashMap<>();
            neg.put("f1", 10 + i);
            neg.put("f2", 20 + i);
            neg.put("label", "neg");
            samples.add(neg);
        }
        return samples;
    }

    @Test
    void wekaRandomForestIsRegistered() {
        Set<String> names = ServiceProvider.of(ClassifierTask.class).getExtensions();
        assertTrue(names.contains("WEKA-RANDOM-FOREST"),
                "注册表必须含 WEKA-RANDOM-FOREST，实际 " + names);
        ClassifierTask task = ServiceProvider.of(ClassifierTask.class).getExtension("weka-random-forest");
        assertNotNull(task);
        assertEquals(WekaRandomForestClassifier.class, task.getClass());
        assertNull(ServiceProvider.of(ClassifierTask.class).getExtension("no-such-classifier"),
                "未知实现必须返回 null");
    }

    @Test
    void trainsPredictsAndEvaluatesRealSamples() {
        ClassifierTask task = ServiceProvider.of(ClassifierTask.class).getExtension("weka-random-forest");
        assertNotNull(task);
        ClassifierTask.Model model = task.train("label", samples());
        assertNotNull(model, "训练后模型必须非空");

        Map<String, Object> probe = new LinkedHashMap<>();
        probe.put("f1", 95);
        probe.put("f2", 85);
        ClassifierTask.Result result = model.predict(probe);
        assertEquals("pos", result.label(), "正类探针必须预测为 pos");
        assertTrue(result.confidence() >= 0.9,
                "正类置信度必须不低于 0.9，实际 " + result.confidence());
        assertEquals(1.0, result.probabilities().get("pos"), 0.001,
                "pos 概率必须为 1.0（线性可分探针实测）");

        ClassifierTask.Report report = model.evaluate(samples());
        assertEquals(20, report.numInstances());
        assertEquals(100.0, report.accuracyPct(), 0.001, "线性可分数据交叉验证必须 100%");
        assertEquals(1.0, report.kappa(), 0.001);
    }

    @Test
    void emptySamplesAreRejected() {
        ClassifierTask task = ServiceProvider.of(ClassifierTask.class).getExtension("weka-random-forest");
        assertNotNull(task);
        assertThrows(RuntimeException.class, () -> task.train("label", List.of()),
                "空样本训练必须显式拒绝（契约要求至少 2 行）");
    }
}
