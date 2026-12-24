package com.chua.deeplearning.support.onnx.timeseries;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.deeplearning.support.engine.ModelRegistry;
import com.chua.deeplearning.support.timeseries.ForecastRequest;
import com.chua.deeplearning.support.timeseries.TimeSeriesForecaster;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link TimeSeriesForecaster} 门户测试：Timestral 注册与权重缺失显式失败。
 *
 * <p>门户入口 = SPI 按名取 {@code onnx} 实现后 {@code forecast/pointForecast}。
 * 真实预测需 Timestral-5M ONNX 权重文件（C 级，本机未注册路径/默认资源时
 * 探针实测抛 {@code IllegalStateException} 点名权重文件未找到），本类断言：
 * 注册表、实现类、未知实现回 {@code null}、无权重时预测显式失败而不是
 * 返回零数组冒充预测结果。</p>
 */
class TimeSeriesForecasterTest {

    private static final double[] CONTEXT = {8.1, 7.6, 7.2, 6.9, 6.8, 7.1, 8.3, 10.2};

    @Test
    void timestralForecasterIsRegistered() {
        Set<String> names = ServiceProvider.of(TimeSeriesForecaster.class).getExtensions();
        assertTrue(names.contains("ONNX"), "注册表必须含 ONNX，实际 " + names);
        TimeSeriesForecaster forecaster = ServiceProvider.of(TimeSeriesForecaster.class).getExtension("onnx");
        assertNotNull(forecaster);
        assertEquals(TimestralTranslator.class, forecaster.getClass());
        assertNull(ServiceProvider.of(TimeSeriesForecaster.class).getExtension("no-such-forecaster"),
                "未知实现必须返回 null");
    }

    @Test
    void forecastWithoutWeightsFailsExplicitly(@TempDir Path emptyDir) {
        withEmptyModelDirs(emptyDir, () -> {
            TimeSeriesForecaster forecaster = ServiceProvider.of(TimeSeriesForecaster.class).getExtension("onnx");
            assertNotNull(forecaster);
            IllegalStateException thrown = assertThrows(IllegalStateException.class,
                    () -> forecaster.forecast(new ForecastRequest(CONTEXT, 3, null)),
                    "无权重文件时预测必须显式失败，不得返回零数组冒充结果");
            assertTrue(thrown.getMessage() != null
                            && thrown.getMessage().contains("Timestral-5M ONNX 权重文件未找到"),
                    "失败信息必须点名权重缺失，实际 " + thrown.getMessage());
        });
    }

    @Test
    void pointForecastWithoutWeightsFailsExplicitly(@TempDir Path emptyDir) {
        withEmptyModelDirs(emptyDir, () -> {
            TimeSeriesForecaster forecaster = ServiceProvider.of(TimeSeriesForecaster.class).getExtension("onnx");
            assertNotNull(forecaster);
            IllegalStateException thrown = assertThrows(IllegalStateException.class,
                    () -> forecaster.pointForecast(CONTEXT, 3),
                    "点预测便捷方法在无权重时同样必须显式失败");
            assertTrue(thrown.getMessage() != null
                            && thrown.getMessage().contains("Timestral-5M ONNX 权重文件未找到"),
                    "失败信息必须点名权重缺失，实际 " + thrown.getMessage());
        });
    }

    /**
     * 在模型根目录与下载缓存目录都指向空临时目录、且禁用远程下载的环境中执行断言，结束后恢复。
     *
     * @param emptyDir 空临时目录
     * @param action   待执行断言
     */
    private static void withEmptyModelDirs(Path emptyDir, Runnable action) {
        String previousRoot = ModelRegistry.getModelRootDir();
        Path defaultExtractRoot = Paths.get(System.getProperty("java.io.tmpdir"), "chua-dl-models");
        ModelRegistry.ModelDownloader previousDownloader = new ModelRegistry.DefaultModelDownloader();
        ModelRegistry.setModelRootDir(emptyDir.resolve("models").toString());
        ModelRegistry.setExtractRoot(emptyDir.resolve("cache"));
        ModelRegistry.setDownloader((url, target) -> {
            throw new java.io.IOException("测试禁用模型下载: " + url);
        });
        try {
            action.run();
        } finally {
            ModelRegistry.setModelRootDir(previousRoot);
            ModelRegistry.setExtractRoot(defaultExtractRoot);
            ModelRegistry.setDownloader(previousDownloader);
        }
    }
}
