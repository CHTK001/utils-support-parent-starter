package com.chua.common.support.browser;

/**
 * 浏览器响应。
 *
 * <p>「页面内 fetch」的结果载体：页面自己发请求，响应以地址、状态码与正文
 * 三段交回调用方（不经过宿主的 HTTP 栈，TLS 指纹与 Cookie 天然一致）。</p>
 *
 * @param url    响应地址
 * @param status 状态码
 * @param body   响应正文
 *
 * @author CH
 * @since 4.0.0.51
 */
public record BrowserResponse(String url, int status, String body) {
}
