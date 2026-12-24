package com.chua.common.support.datasearch.music.spi;

import com.chua.common.support.datasearch.music.model.MusicOverview;
import com.chua.common.support.datasearch.music.model.MusicPlaylistDetail;
import com.chua.common.support.datasearch.music.model.MusicSourceOption;
import com.chua.common.support.datasearch.music.model.MusicTrackDetail;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link MusicSourceProvider} 门户测试。
 *
 * <p>测试从 SPI 门户取实现，并只断言公开来源信息、概览和详情契约。
 * 网络搜索与播放详情的真实上游链路由外部验收覆盖；本类不反射私有 JSON 映射函数。</p>
 */
class MusicSourceProviderTest {

    @Test
    void neteasePortalExposesSourceOverviewAndDetailIdentity() {
        MusicSourceProvider provider = ServiceProvider.of(MusicSourceProvider.class)
                .getExtension("netease");
        assertTrue(provider != null, "netease 音乐门户必须已注册");

        MusicSourceOption source = provider.getSource();
        assertEquals("netease", source.getCode());
        assertEquals("网易云音乐", source.getName());
        assertTrue(source.getEnabled(), "网易云音乐源默认必须可用");

        MusicOverview overview = provider.getOverview();
        assertEquals(List.of(), overview.getHotKeywords(), "离线概览没有上游数据时必须返回空热词");
        assertEquals(List.of(), overview.getFeaturedPlaylists(), "离线概览没有上游数据时必须返回空歌单");

        MusicTrackDetail track = provider.getTrackDetail("track-1");
        assertEquals("track-1", track.getTrackId());
        assertEquals("netease", track.getSource());

        MusicPlaylistDetail playlist = provider.getPlaylistDetail("playlist-1");
        assertEquals("playlist-1", playlist.getPlaylistId());
        assertEquals("netease", playlist.getSource());
    }

    @Test
    void tencentPortalExposesSourceIdentityContract() {
        MusicSourceProvider provider = ServiceProvider.of(MusicSourceProvider.class)
                .getExtension("tx");
        assertTrue(provider != null, "QQ 音乐门户必须已注册");

        MusicSourceOption source = provider.getSource();
        assertEquals("tx", source.getCode());
        assertEquals("QQ音乐", source.getName());
        assertTrue(source.getEnabled(), "QQ 音乐源默认必须可用");
    }
}
