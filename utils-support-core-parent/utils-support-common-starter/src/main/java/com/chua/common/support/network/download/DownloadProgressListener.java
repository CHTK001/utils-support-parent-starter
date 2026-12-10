package com.chua.common.support.network.download;

/**
 * 下载进度回调。
 *
 * <p>下载器按字节回传进度，供调用方渲染进度条或做分片汇总。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface DownloadProgressListener {

    /**
     * 进度回调。
     *
     * @param downloaded 已下载字节数
     * @param total      总字节数（未知时为 0 或负数）
     */
    void onProgress(long downloaded, long total);
}
