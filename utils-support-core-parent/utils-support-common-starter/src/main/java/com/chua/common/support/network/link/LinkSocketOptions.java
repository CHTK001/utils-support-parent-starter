package com.chua.common.support.network.link;

/**
 * {@link LinkSocket} 打开参数。
 *
 * @param deviceName       网卡名称（必填，如 {@code eth0}）
 * @param etherType        绑定的以太类型；默认 {@link LinkEtherType#ALL} 接收全部帧
 * @param promiscuous      是否开启混杂模式（需要 CAP_NET_RAW / root）
 * @param readTimeoutMillis 默认读取超时：0 表示无限等待，大于 0 为毫秒
 * @author CH
 * @since 4.0.0.51
 */
public record LinkSocketOptions(
        String deviceName,
        int etherType,
        boolean promiscuous,
        int readTimeoutMillis) {

    /**
     * 紧凑构造器校验。
     */
    public LinkSocketOptions {
        if (deviceName == null || deviceName.isBlank()) {
            throw new IllegalArgumentException("网卡名称不能为空");
        }
        deviceName = deviceName.trim();
        if (etherType < 0 || etherType > 0xFFFF) {
            throw new IllegalArgumentException("etherType 必须在 0..65535: " + etherType);
        }
        if (readTimeoutMillis < 0) {
            throw new IllegalArgumentException("readTimeoutMillis 不能为负数: " + readTimeoutMillis);
        }
    }

    /**
     * 创建指定网卡的默认选项（接收全部帧、非混杂、无限等待）。
     *
     * @param deviceName 网卡名称
     * @return 默认选项
     */
    public static LinkSocketOptions defaults(String deviceName) {
        return new LinkSocketOptions(deviceName, LinkEtherType.ALL, false, 0);
    }

    /**
     * 创建构建器。
     *
     * @return 构建器
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * {@link LinkSocketOptions} 构建器。
     */
    public static final class Builder {

        /**
         * 网卡名称
         */
        private String deviceName;

        /**
         * 绑定的以太类型
         */
        private int etherType = LinkEtherType.ALL;

        /**
         * 是否混杂模式
         */
        private boolean promiscuous;

        /**
         * 读取超时（毫秒）
         */
        private int readTimeoutMillis;

        /**
         * 设置网卡名称。
         *
         * @param deviceName 网卡名称
         * @return 当前构建器
         */
        public Builder deviceName(String deviceName) {
            this.deviceName = deviceName;
            return this;
        }

        /**
         * 设置绑定以太类型。
         *
         * @param etherType EtherType 或 {@link LinkEtherType#ALL}
         * @return 当前构建器
         */
        public Builder etherType(int etherType) {
            this.etherType = etherType;
            return this;
        }

        /**
         * 设置是否开启混杂模式。
         *
         * @param promiscuous 混杂模式
         * @return 当前构建器
         */
        public Builder promiscuous(boolean promiscuous) {
            this.promiscuous = promiscuous;
            return this;
        }

        /**
         * 设置默认读取超时（毫秒，0 表示无限等待）。
         *
         * @param readTimeoutMillis 读取超时
         * @return 当前构建器
         */
        public Builder readTimeoutMillis(int readTimeoutMillis) {
            this.readTimeoutMillis = readTimeoutMillis;
            return this;
        }

        /**
         * 构建选项。
         *
         * @return 不可变选项
         */
        public LinkSocketOptions build() {
            return new LinkSocketOptions(deviceName, etherType, promiscuous, readTimeoutMillis);
        }
    }
}
