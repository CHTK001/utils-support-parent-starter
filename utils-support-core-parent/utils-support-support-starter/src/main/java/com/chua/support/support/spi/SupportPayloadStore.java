package com.chua.support.support.spi;

import com.chua.support.support.protocol.SupportFragment;
import com.chua.support.support.protocol.SupportManifest;

import java.util.List;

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

    /**
     * 已登记的对象标识集合（运维列表用）。
     *
     * @return 不可变集合；默认空集表示实现不支持枚举
     */
    default java.util.Set<String> objectIds() {
        return java.util.Set.of();
    }

    /**
     * 某对象的全部版本清单（新版本在后）。
     *
     * @param objectId 对象标识
     * @return 清单列表；实现不支持历史时只返回当前代或空
     */
    default List<SupportManifest> versions(String objectId) {
        SupportManifest current = current(objectId);
        return current == null ? List.of() : List.of(current);
    }

    /**
     * 取指定历史版本清单。
     *
     * @param objectId 对象标识
     * @param version  版本号
     * @return 清单，不存在返回 null
     */
    default SupportManifest manifest(String objectId, long version) {
        SupportManifest current = current(objectId);
        return current != null && current.version() == version ? current : null;
    }

    /**
     * 取指定历史版本的完整源码。
     *
     * @param objectId 对象标识
     * @param version  版本号
     * @return 源码文本，不存在返回 null
     */
    default String source(String objectId, long version) {
        SupportManifest manifest = manifest(objectId, version);
        if (manifest == null) {
            return null;
        }
        StringBuilder builder = new StringBuilder(manifest.sourceLength());
        for (int i = 0; i < manifest.fragmentCount(); i++) {
            SupportFragment fragment = fragment(objectId, version, i);
            if (fragment == null) {
                return null;
            }
            builder.append(new String(fragment.bytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
        return builder.toString();
    }

    /**
     * 回滚到指定历史版本：以新版本号重新发布该版源码，绝不改写旧版本内容。
     *
     * @param objectId       对象标识
     * @param targetVersion  目标历史版本号
     * @param fragmentSize   新版本分片大小
     * @return 回滚后的新版本清单；目标不存在返回 null
     */
    default SupportManifest rollback(String objectId, long targetVersion, int fragmentSize) {
        String source = source(objectId, targetVersion);
        return source == null ? null : publish(objectId, source, fragmentSize);
    }

    /**
     * 删除一个对象及其全部版本。
     *
     * @param objectId 对象标识
     * @return 删除成功返回 true；默认实现不支持删除
     */
    default boolean remove(String objectId) {
        return false;
    }
}
