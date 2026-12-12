package com.chua.support.support.spi;

import com.chua.support.support.protocol.SupportFragment;
import com.chua.support.support.protocol.SupportManifest;

/**
 * 服务端载荷数据源：按对象标识发布源码版本、按清单切分片下发。
 *
 * <p>本模块只定义契约：谁持有源码、落在哪里（内存、文件、数据库）由宿主决定。
 * 内存实现只为单机与测试兜底；生产宿主注入自己的实现（例如读配置中心或
 * 数据库台账），本契约不感知存储细节。每次发布必须产生单调递增的新版本、
 * 新的分片集与清单，不得原地改旧版本内容。</p>
 */
public interface SupportPayloadStore {

    /**
     * 发布一个对象的新版本：源码整体替换，version 必须大于上一版本。
     *
     * @param objectId    对象标识
     * @param source      完整源码文本（UTF-8）
     * @param fragmentSize 分片大小（字节）
     * @return 新版本清单（已签名由调用方补签或实现内补签）
     */
    SupportManifest publish(String objectId, String source, int fragmentSize);

    /**
     * 取对象当前清单。
     *
     * @param objectId 对象标识
     * @return 清单，不存在返回 null
     */
    SupportManifest current(String objectId);

    /**
     * 取指定版本、序号的分片。
     *
     * @param objectId 对象标识
     * @param version  版本号
     * @param index    分片序号
     * @return 分片，不存在返回 null
     */
    SupportFragment fragment(String objectId, long version, int index);

    /**
     * 对象是否存在。
     *
     * @param objectId 对象标识
     * @return 存在返回 true
     */
    default boolean exists(String objectId) {
        return current(objectId) != null;
    }
}
