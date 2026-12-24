package com.chua.common.support.datasearch.video.spi;

import com.chua.common.support.datasearch.network.lang.code.ReturnPageResult;
import com.chua.common.support.datasearch.video.model.SubtitleSearchRequest;
import com.chua.common.support.datasearch.video.model.SubtitleSearchResult;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SubtitleSearchProvider} 门户测试。
 *
 * <p>外部 SubHD 地址没有可注入端点，本批只保留可离线证明的公开业务边界：
 * 空关键词必须被门户拒绝并返回可读失败结果。私有 HTML 解析函数不作为 JUnit 入口。</p>
 */
class SubtitleSearchProviderTest {

    @Test
    void blankKeywordIsRejectedBySubtitlePortal() {
        SubtitleSearchProvider provider = ServiceProvider.of(SubtitleSearchProvider.class)
                .getExtension("subhd");
        assertTrue(provider != null, "subhd 字幕门户必须已注册");

        ReturnPageResult<SubtitleSearchResult> blank = provider.searchSubtitles(
                SubtitleSearchRequest.builder().keyword("").page(1).pageSize(10).build());

        assertFalse(blank.isSuccess(), "空关键词不得进入外部搜索链路");
        assertEquals("关键词不能为空", blank.getMessage(), "调用方必须拿到可读参数错误");
    }
}
