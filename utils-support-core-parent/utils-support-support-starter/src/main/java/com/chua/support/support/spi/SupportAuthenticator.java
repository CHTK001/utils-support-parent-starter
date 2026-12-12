package com.chua.support.support.spi;

import com.chua.support.support.protocol.SupportAuth;

/**
 * 客户端身份认证契约：服务端凭什么相信对端是已登记的客户端。
 *
 * <p>传输层 keylog 只做加密，不证明身份（临时公钥人人可取）。因此身份独立一层：
 * 初始实现是 appkey 模式（{@link AppKeySupportAuthenticator}）；后续接 oauth 时
 * 宿主注入自己的实现进同一契约，协议帧字段不需变。</p>
 */
public interface SupportAuthenticator {

    /**
     * 校验一次请求。
     *
     * @param auth          请求携带的认证材料，可为 null（匿名）
     * @param payloadDigest 请求正文摘要（绑定 objectId/version/index 到签名）
     * @return 通过返回 true；口径：拿不到密钥或签名不符一律 false，由调用方回 UNAUTHORIZED
     */
    boolean authenticate(SupportAuth auth, String payloadDigest);
}
