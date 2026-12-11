package com.chua.common.support.storage.request;

import com.chua.common.support.utils.StringUtils;
import lombok.Builder;
import lombok.Data;

/**
 * 文件存在性检查请求对象。
 *
 * @author CH
 * @since 1.0
 */
@Data
@Builder
public class ExistObjectRequest {

    /**
     * 文件名（含扩展名）。
     */
    private String fileName;

    /**
     * 文件路径。
     */
    private String filePath;

    /**
     * 获取完整的对象 键。
     *
     * @return 完整的 键（路径 + 文件名）
     */
    public String getKey() {
        if (StringUtils.isBlank(filePath)) {
            return fileName;
        }
        if (StringUtils.isBlank(fileName)) {
            // 只给 filePath 时它就是完整 key；拼 "/" + null 会得到 "a/b.txt/null"
            return filePath;
        }
        return filePath.endsWith("/") ? filePath + fileName : filePath + "/" + fileName;
    }
}
