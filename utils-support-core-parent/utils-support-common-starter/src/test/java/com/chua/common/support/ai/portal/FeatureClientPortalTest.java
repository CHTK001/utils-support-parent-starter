package com.chua.common.support.ai.portal;

import com.chua.common.support.ai.feature.FeatureClient;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static com.chua.common.support.ai.portal.AiPortalTestSupport.assertContainsAll;
import static com.chua.common.support.ai.portal.AiPortalTestSupport.assertModelDeclarations;
import static com.chua.common.support.ai.portal.AiPortalTestSupport.featureSetting;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FeatureClient} 门户测试。
 *
 * <p>覆盖 opencv / onnx / pytorch / safetensors / tensorflow / paddle / mxnet 七个本地引擎实现。</p>
 *
 * <p><b>未实测</b>：各引擎真实特征提取（需要已下载权重 / 原生库），本测试只覆盖注册表、
 * 能力声明、模态不支持与模型缺失的显式失败。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class FeatureClientPortalTest {

    /**
     * 运行时真实注册的 provider 名。
     */
    private static final Set<String> EXPECTED = Set.of(
            "MXNET", "ONNX", "OPENCV", "PADDLE", "PYTORCH", "SAFETENSORS", "TENSORFLOW");

    @BeforeEach
    void requireModule() {
        AiPortalTestSupport.requireImplementation(FeatureClient.class, "ONNX",
                "utils-support-deeplearning-onnx-starter");
    }

    /**
     * 注册表完整、名称非空、实现类映射齐全。
     */
    @Test
    void spiCatalogRegistersEveryFeatureProvider() {
        ServiceProvider<FeatureClient> provider = ServiceProvider.of(FeatureClient.class);
        Set<String> names = provider.getExtensions();
        assertEquals(7, names.size(), "特征 provider 注册数: " + names);
        assertContainsAll(EXPECTED, names);
        for (String name : names) {
            assertNotNull(name);
            assertTrue(!name.isBlank(), "注册名不得为空白");
            assertNotNull(provider.listType().get(name), "缺少实现类映射: " + name);
        }
    }

    /**
     * 形态②：全部实现需要构造参数，{@code getExtension} 恒 null，{@code getNewExtension} 可取。
     */
    @Test
    void everyProviderIsInstantiableThroughConstructorArgs() {
        ServiceProvider<FeatureClient> provider = ServiceProvider.of(FeatureClient.class);
        for (String name : provider.getExtensions()) {
            assertNull(provider.getExtension(name), "带参实现不得用无参 getExtension: " + name);
            FeatureClient client = provider.getNewExtension(name, featureSetting(name.toLowerCase()));
            assertNotNull(client, "getNewExtension 必须能创建: " + name);
        }
    }

    /**
     * 未知 provider 必须显式返回 null。
     */
    @Test
    void unknownProviderIsExplicitlyUnavailable() {
        ServiceProvider<FeatureClient> provider = ServiceProvider.of(FeatureClient.class);
        assertNull(provider.getNewExtension("__no_such_provider__", featureSetting("__no_such_provider__")));
        assertNull(FeatureClient.create("__no_such_provider__", "k"));
    }

    /**
     * 能力声明必须结构良好；声明了模型的引擎不得出现空白 id。
     */
    @Test
    void capabilityDeclarationsAreWellFormed() {
        ServiceProvider<FeatureClient> provider = ServiceProvider.of(FeatureClient.class);
        for (String name : provider.getExtensions()) {
            FeatureClient client = provider.getNewExtension(name, featureSetting(name.toLowerCase()));
            if (client == null) {
                continue;
            }
            assertModelDeclarations(name, client.models(), client.listModels());
        }

        FeatureClient opencv = provider.getNewExtension("opencv", featureSetting("opencv"));
        assertNotNull(opencv);
        assertEquals(8, opencv.listModels().size(), "opencv 必须声明 8 个模型: " + opencv.listModels());
    }

    /**
     * 文本模态不支持时必须显式 {@link UnsupportedOperationException}，不得返回空向量。
     */
    @Test
    void unsupportedTextModalityFailsExplicitly() {
        FeatureClient onnx = FeatureClient.create("onnx", "");
        assertNotNull(onnx);
        assertThrows(UnsupportedOperationException.class, () -> onnx.extract("hello"));
    }

    /**
     * 模型缺失/输入非法时图像提取必须显式失败，不得返回空向量。
     */
    @Test
    void invalidImageWithoutModelFailsExplicitly() {
        FeatureClient onnx = FeatureClient.create("onnx", "");
        assertNotNull(onnx);
        assertThrows(RuntimeException.class, () -> onnx.extractImage(new byte[]{0, 1, 2, 3}));
    }
}
