package com.chua.support.support.spi;

/**
 * 对象更新监听：客户端对象被替换或替换失败时的通知出口。
 *
 * <p>监听在新对象已原子换入持有器之后触发（失败路径触发 {@link #onFailed}，
 * 此时旧对象仍在持有器中继续服务）。监听实现不得阻塞拉取线程本身的后续工作
 * （调用方在独立线程回调）；抛异常只记日志，不回滚已生效的替换。</p>
 */
public interface SupportUpdateListener {

    /**
     * 对象已更新（新版本已换入）。
     *
     * @param objectId 对象标识
     * @param version  新版本号
     * @param instance 新对象实例（可能为任意类型，创建失败走 {@link #onFailed}）
     */
    default void onUpdated(String objectId, long version, Object instance) {
    }

    /**
     * 更新失败（旧对象保持不变）。
     *
     * @param objectId  对象标识
     * @param version   目标版本号（拉到清单的版本，拉取失败时为已知版本）
     * @param throwable 失败原因（可读文案的异常链）
     */
    default void onFailed(String objectId, long version, Throwable throwable) {
    }

    /**
     * 版本未变，本轮跳过（不触发重编译）。
     *
     * @param objectId 对象标识
     * @param version  当前版本号
     */
    default void onNotChanged(String objectId, long version) {
    }
}
