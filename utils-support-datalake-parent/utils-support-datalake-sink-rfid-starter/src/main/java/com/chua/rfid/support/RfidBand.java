package com.chua.rfid.support;

/**
 * RFID 频段与空口协议族。
 *
 * <p>门面 {@link RfidReader} 只描述盘存/读写语义，频段差异收敛到本枚举与
 * {@link RfidCodec} 实现：新增频段 = 新增枚举值 + 一个 Codec 实现 + 索引一行，
 * 门面与采集器不改。</p>
 *
 * <ul>
 *   <li>{@link #UHF_EPC_GEN2}：860~960MHz，EPC C1G2 / ISO 18000-6C，远距离盘存主流</li>
 *   <li>{@link #HF_ISO15693}：13.56MHz，ISO 15693（vicinity），图书/门禁近场</li>
 *   <li>{@link #HF_ISO14443}：13.56MHz，ISO 14443（A/B 型），非接卡片</li>
 *   <li>{@link #LF_125K}：125kHz，低速近场，只读盘存为主</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.51
 */
public enum RfidBand {

    /**
     * 超高频 EPC Gen2（ISO 18000-6C）。
     */
    UHF_EPC_GEN2("uhf-epc-gen2", "uhf"),

    /**
     * 高频 ISO 15693。
     */
    HF_ISO15693("hf-iso15693", "hf15693"),

    /**
     * 高频 ISO 14443。
     */
    HF_ISO14443("hf-iso14443", "hf14443"),

    /**
     * 低频 125kHz。
     */
    LF_125K("lf-125k", "lf");

    /**
     * 对应的 SPI 扩展名（编解码实现按此名注册）。
     */
    private final String spiType;

    /**
     * 别名（兼容配置里写的短名）。
     */
    private final String alias;

    /**
     * 构造频段枚举。
     *
     * @param spiType SPI 扩展名
     * @param alias   别名
     */
    RfidBand(String spiType, String alias) {
        this.spiType = spiType;
        this.alias = alias;
    }

    /**
     * 获取 SPI 扩展名。
     *
     * @return 扩展名
     */
    public String getSpiType() {
        return spiType;
    }

    /**
     * 获取别名。
     *
     * @return 别名
     */
    public String getAlias() {
        return alias;
    }

    /**
     * 按名称解析频段（枚举名、SPI 名或别名，忽略大小写）。
     *
     * @param name 频段名，可为 null
     * @return 频段，未匹配返回 {@code null}
     */
    public static RfidBand fromName(String name) {
        if (name == null) {
            return null;
        }
        String trimmed = name.trim();
        for (RfidBand band : values()) {
            if (band.name().equalsIgnoreCase(trimmed)
                    || band.spiType.equalsIgnoreCase(trimmed)
                    || band.alias.equalsIgnoreCase(trimmed)) {
                return band;
            }
        }
        return null;
    }
}
