package com.chua.common.support.network.server.request;

import com.chua.common.support.spi.annotations.Spi;

import java.util.List;
import java.util.Map;

/**
 * Multipart/form-data 解析器 SPI。
 *
 * <p>将 multipart 请求体解析为 {@link FormFile} 列表，供各 HttpServer 实现按需调用。
 * 本接口不绑定具体实现：{@code utils-support-multipart-starter} 提供纯 JDK 实现
 * （SPI 名称 {@code jdk}，标记为默认实现）与基于 Apache Commons FileUpload2 的实现
 * （SPI 名称 {@code fileupload}）。
 *
 * @author CH
 * @since 2026/07/17
 */
@Spi
public interface MultipartParser {

    /**
     * 解析 multipart/form-data 请求体中的文件上传。
     * @param body 请求体，不允许为 null
     * @param contentType 内容类型，不允许为 null
     * @return 结果列表，无数据时为空列表
     */
    List<FormFile> parse(byte[] body, String contentType);

    /**
     * 流式解析 multipart/form-data 请求体中的文件上传。
     *
     * <p>S4 入口：从 {@code InputStream} 增量读，超阈值的文件部分直接落临时文件，
     * 返回的 {@link FormFile} 携带磁盘路径、{@code data} 为 null（{@code getData()}
     * 懒加载）；小文件仍驻内存。默认实现等价于「整块读完后走 {@link #parse(byte[], String)}」，
     * 未实现流式的解析器（如 JDK 版）行为与既有全量路径完全一致。</p>
     *
     * @param in          请求体流，不允许为 null；调用方负责在解析期间保持打开
     * @param contentType 内容类型，不允许为 null
     * @return 结果列表，无数据时为空列表
     */
    default List<FormFile> parse(java.io.InputStream in, String contentType) {
        try {
            return parse(in.readAllBytes(), contentType);
        } catch (java.io.IOException e) {
            return java.util.Collections.emptyList();
        }
    }

    /**
     * 判断此解析器是否支持指定的 Content-Type。
     * @param contentType 内容类型，不允许为 null
     * @return 是否成功（true 表示成功）
     */
    boolean support(String contentType);

    /**
     * 解析 multipart/form-data 请求体中的表单字段。
     *
     * @param body        完整请求体字节数组
     * @param contentType Content-Type 头（含 boundary）
     * @return 表单字段名到值的映射，无字段或解析失败时返回空 Map
     */
    default Map<String, String> parseFormFields(byte[] body, String contentType) {
        return java.util.Collections.emptyMap();
    }
}
