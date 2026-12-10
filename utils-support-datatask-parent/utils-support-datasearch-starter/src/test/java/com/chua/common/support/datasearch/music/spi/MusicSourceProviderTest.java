package com.chua.common.support.datasearch.music.spi;

import com.chua.common.support.datasearch.music.spi.impl.NeteaseMusicSourceProvider;
import com.chua.common.support.datasearch.music.spi.impl.TencentMusicSourceProvider;

import com.chua.common.support.datasearch.music.model.MusicPlaylistDetail;
import com.chua.common.support.datasearch.music.model.MusicPlaylistSummary;
import com.chua.common.support.datasearch.music.model.MusicSourceOption;
import com.chua.common.support.datasearch.music.model.MusicTrackDetail;
import com.chua.common.support.datasearch.music.model.MusicTrackSummary;
import com.chua.common.support.datasearch.music.spi.MusicSourceProvider;
import com.chua.common.support.spi.ServiceProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 音乐源实现单元测试：SPI 注册、源选项、网易云 / QQ 音乐节点映射
 * 与离线契约（概览、详情占位）。
 *
 * <p>离线口径：全部经反射调用节点映射纯函数，不发起任何网络请求。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class MusicSourceProviderTest {

    /**
     * 响应解析用的映射器。
     */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * 网易云歌单节点映射字段。
     */
    @Test
    void neteaseToPlaylistSummaryMapsFields() throws Exception {
        NeteaseMusicSourceProvider provider = new NeteaseMusicSourceProvider();
        JsonNode item = MAPPER.readTree(
                "{\"id\":123,\"name\":\"歌单A\",\"description\":\"desc\","
                        + "\"coverImgUrl\":\"https://cover\",\"creator\":{\"nickname\":\"作者\"},"
                        + "\"trackCount\":10,\"playCount\":1000}");

        MusicPlaylistSummary summary = invokeToPlaylistSummary(provider, item);

        assertEquals("123", summary.getPlaylistId());
        assertEquals("netease", summary.getSource());
        assertEquals("歌单A", summary.getTitle());
        assertEquals("desc", summary.getDescription());
        assertEquals("https://cover", summary.getCoverUrl());
        assertEquals("作者", summary.getAuthor());
        assertEquals(10, summary.getTrackCount().intValue());
        assertEquals(1000L, summary.getPlayCount().longValue());
    }

    /**
     * 两个内置源的选项口径。
     */
    @Test
    void sourceOptions() {
        MusicSourceOption netease = new NeteaseMusicSourceProvider().getSource();
        assertEquals("netease", netease.getCode());
        assertEquals("网易云音乐", netease.getName());
        assertTrue(netease.getEnabled(), "网易云源应默认启用");

        MusicSourceOption tencent = new TencentMusicSourceProvider().getSource();
        assertEquals("tx", tencent.getCode());
        assertEquals("QQ音乐", tencent.getName());
        assertTrue(tencent.getEnabled(), "QQ 音乐源应默认启用");
    }

    /**
     * SPI 注册：索引含两个实现，getExtension 可解析。
     */
    @Test
    void spiRegistration() {
        assertTrue(ServiceProvider.of(MusicSourceProvider.class).getExtensions().contains("NETEASE"),
                "应注册 netease");
        assertTrue(ServiceProvider.of(MusicSourceProvider.class).getExtensions().contains("TX"),
                "应注册 tx");
        assertInstanceOf(NeteaseMusicSourceProvider.class,
                ServiceProvider.of(MusicSourceProvider.class).getExtension("netease"));
        assertInstanceOf(TencentMusicSourceProvider.class,
                ServiceProvider.of(MusicSourceProvider.class).getExtension("tx"));
    }

    /**
     * 网易云歌曲节点映射字段（时长由毫秒转秒）。
     */
    @Test
    void neteaseToTrackSummaryMapsFields() throws Exception {
        NeteaseMusicSourceProvider provider = new NeteaseMusicSourceProvider();
        JsonNode item = MAPPER.readTree(
                "{\"id\":1,\"name\":\"歌曲\",\"artists\":[{\"name\":\"甲\"},{\"name\":\"乙\"}],"
                        + "\"album\":{\"name\":\"专辑\",\"picUrl\":\"https://pic\"},\"dt\":123000}");

        MusicTrackSummary summary = invokeNeteaseToTrackSummary(provider, item);

        assertEquals("1", summary.getTrackId());
        assertEquals("netease", summary.getSource());
        assertEquals("歌曲", summary.getTitle());
        assertEquals("甲,乙", summary.getArtist());
        assertEquals("专辑", summary.getAlbum());
        assertEquals("https://pic", summary.getCoverUrl());
        assertEquals(123, summary.getDurationSeconds().intValue(), "毫秒应换算为秒");
    }

    /**
     * 网易云离线契约：概览与详情占位不触网。
     */
    @Test
    void neteaseOfflineContract() {
        NeteaseMusicSourceProvider provider = new NeteaseMusicSourceProvider();

        assertNotNull(provider.getOverview(), "概览应可离线构建");

        MusicTrackDetail track = provider.getTrackDetail("t1");
        assertEquals("t1", track.getTrackId());
        assertEquals("netease", track.getSource());

        MusicPlaylistDetail playlist = provider.getPlaylistDetail("p1");
        assertEquals("p1", playlist.getPlaylistId());
        assertEquals("netease", playlist.getSource());
    }

    /**
     * QQ 音乐歌曲节点映射字段（缺 media_mid 时返回空）。
     */
    @Test
    void tencentToTrackSummaryMapsFields() throws Exception {
        TencentMusicSourceProvider provider = new TencentMusicSourceProvider();
        JsonNode item = MAPPER.readTree(
                "{\"mid\":\"m1\",\"title\":\"歌曲\",\"title_extra\":\"\","
                        + "\"singer\":[{\"name\":\"甲\"}],\"album\":{\"mid\":\"am\",\"name\":\"专辑\"},"
                        + "\"interval\":200,\"file\":{\"media_mid\":\"mm\"}}");

        MusicTrackSummary summary = invokeTencentToTrackSummary(provider, item);

        assertEquals("m1", summary.getTrackId());
        assertEquals("tx", summary.getSource());
        assertEquals("歌曲", summary.getTitle());
        assertEquals("甲", summary.getArtist());
        assertEquals("专辑", summary.getAlbum());
        assertEquals("https://y.gtimg.cn/music/photo_new/T002R500x500M000am.jpg",
                summary.getCoverUrl());
        assertEquals(200, summary.getDurationSeconds().intValue());
    }

    /**
     * QQ 音乐音质选择：flac 优先，其次 320k，默认 128k。
     */
    @Test
    void tencentSelectQuality() throws Exception {
        TencentMusicSourceProvider provider = new TencentMusicSourceProvider();

        assertEquals("flac", invokeSelectQuality(provider,
                MAPPER.readTree("{\"file\":{\"size_flac\":1}}")), "存在 flac 应选 flac");
        assertEquals("320k", invokeSelectQuality(provider,
                MAPPER.readTree("{\"file\":{\"size_320mp3\":1}}")), "仅 320k 应选 320k");
        assertEquals("128k", invokeSelectQuality(provider,
                MAPPER.readTree("{\"file\":{}}")), "无更高音质应选 128k");
    }

    /**
     * 反射调用网易云私有 toPlaylistSummary(JsonNode)。
     */
    private static MusicPlaylistSummary invokeToPlaylistSummary(NeteaseMusicSourceProvider provider,
                                                                JsonNode item) throws Exception {
        Method method = NeteaseMusicSourceProvider.class.getDeclaredMethod("toPlaylistSummary",
                JsonNode.class);
        method.setAccessible(true);
        return (MusicPlaylistSummary) method.invoke(provider, item);
    }

    /**
     * 反射调用网易云私有 toTrackSummary(JsonNode)。
     */
    private static MusicTrackSummary invokeNeteaseToTrackSummary(NeteaseMusicSourceProvider provider,
                                                                 JsonNode item) throws Exception {
        Method method = NeteaseMusicSourceProvider.class.getDeclaredMethod("toTrackSummary",
                JsonNode.class);
        method.setAccessible(true);
        return (MusicTrackSummary) method.invoke(provider, item);
    }

    /**
     * 反射调用 QQ 音乐私有 toTrackSummary(JsonNode)。
     */
    private static MusicTrackSummary invokeTencentToTrackSummary(TencentMusicSourceProvider provider,
                                                                 JsonNode item) throws Exception {
        Method method = TencentMusicSourceProvider.class.getDeclaredMethod("toTrackSummary",
                JsonNode.class);
        method.setAccessible(true);
        return (MusicTrackSummary) method.invoke(provider, item);
    }

    /**
     * 反射调用 QQ 音乐私有 selectQuality(JsonNode)。
     */
    private static String invokeSelectQuality(TencentMusicSourceProvider provider, JsonNode item)
            throws Exception {
        Method method = TencentMusicSourceProvider.class.getDeclaredMethod("selectQuality",
                JsonNode.class);
        method.setAccessible(true);
        return (String) method.invoke(provider, item);
    }
}
