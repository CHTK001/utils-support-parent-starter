package com.chua.deeplearning.support.onnx;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.deeplearning.support.reid.PersonTrack;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link PersonTrack} 门户测试：跨帧轨迹归并真实往返。
 *
 * <p>门户入口 = SPI 按名取 {@code onnx} 实现后 {@code observe}。
 * 同一人同特征跨摄像头观测必须并入同一轨迹（探针实测 T1 两次），
 * 不同特征必须开新轨迹（T2），检索返回按相似度命中。</p>
 */
class PersonTrackTest {

    @Test
    void onnxPersonTrackIsRegistered() {
        Set<String> names = ServiceProvider.of(PersonTrack.class).getExtensions();
        assertTrue(names.contains("ONNX"), "注册表必须含 ONNX，实际 " + names);
        PersonTrack track = PersonTrack.create("onnx", "");
        assertNotNull(track);
        assertEquals(OnnxPersonTrack.class, track.getClass());
    }

    @Test
    void sameFeatureMergesAcrossCameras() {
        PersonTrack track = PersonTrack.create("onnx", "");
        assertNotNull(track);
        long now = System.currentTimeMillis();
        PersonTrack.Observation first = track.observe("camA", "f1", new float[]{1f, 0f, 0f}, now);
        assertNotNull(first.trackId(), "新建轨迹必须发轨迹 ID");
        assertFalse(first.matched(), "首次观测不得命中");

        PersonTrack.Observation again = track.observe("camB", "f2", new float[]{1f, 0f, 0f}, now + 1000);
        assertEquals(first.trackId(), again.trackId(), "同特征跨摄像头必须并入同一轨迹");
        assertTrue(again.matched(), "同特征跨摄像头观测必须命中已有轨迹");

        PersonTrack.Observation other = track.observe("camA", "f3", new float[]{0f, 1f, 0f}, now + 2000);
        assertNotNull(other.trackId());
        assertTrue(!first.trackId().equals(other.trackId()), "不同特征必须开新轨迹");

        assertEquals(2, track.trackCount(), "应有两条轨迹");
        List<PersonTrack.TrackMatch> hits = track.search(new float[]{1f, 0f, 0f}, 5);
        assertNotNull(hits);
        assertTrue(!hits.isEmpty(), "按特征检索必须命中");
        assertEquals(first.trackId(), hits.get(0).summary().trackId(),
                "同特征查询首命中必须是第一条轨迹");
    }
}
