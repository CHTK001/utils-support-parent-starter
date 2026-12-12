package com.chua.support.support.server;

import com.chua.common.support.network.tcp.callback.TcpServerHandler;
import com.chua.support.support.protocol.SupportAuth;
import com.chua.support.support.protocol.SupportFragment;
import com.chua.support.support.protocol.SupportFrame;
import com.chua.support.support.protocol.SupportManifest;
import com.chua.support.support.spi.SupportAuthenticator;
import com.chua.support.support.spi.SupportPayloadStore;
import lombok.extern.slf4j.Slf4j;

import java.util.Objects;

/**
 * 服务端帧处理：验签 → 比版本 → 发清单或发分片。
 *
 * <p>挂在现成 {@code TcpServer} 的 {@code setHandler} 上（通常是 JdkTcpServer），
 * 传输加密由 {@code ServerSetting} 的 keylog 流式加密承担，本处理器只见明文帧。
 * 清单签名由 {@code manifestSignerSecret} 补签：这把是服务端签发密钥，与客户端
 * 身份密钥（appkey 共享密钥）是两回事。</p>
 */
@Slf4j
public final class SupportTcpServerHandler implements TcpServerHandler {

    private final SupportPayloadStore store;
    private final SupportAuthenticator authenticator;
    private final String manifestSignSecret;

    /**
     * 构造。
     *
     * @param store               载荷数据源
     * @param authenticator       身份认证（appkey 模式；后续可换 oauth 实现）
     * @param manifestSignSecret  清单签发密钥，非空时服务端在发清单前补签
     */
    public SupportTcpServerHandler(SupportPayloadStore store, SupportAuthenticator authenticator, String manifestSignSecret) {
        this.store = Objects.requireNonNull(store, "store");
        this.authenticator = Objects.requireNonNull(authenticator, "authenticator");
        this.manifestSignSecret = manifestSignSecret == null ? "" : manifestSignSecret;
    }

    @Override
    public byte[] handle(byte[] request) {
        SupportFrame.PullRequest pull;
        try {
            pull = SupportFrame.PullRequest.decode(request);
        } catch (Exception e) {
            log.warn("[support] 请求帧解码失败: {}", e.getMessage());
            return SupportFrame.PullResponse.error(SupportFrame.STATUS_ERROR, "请求帧损坏: " + e.getMessage()).encode();
        }
        String digest = SupportFrame.digest(pull);
        SupportAuth auth = pull.auth();
        if (auth == null || !authenticator.authenticate(auth, digest)) {
            log.warn("[support] 认证未通过: objectId={} op={}", pull.objectId(), pull.op());
            return SupportFrame.PullResponse.error(SupportFrame.STATUS_UNAUTHORIZED, "认证未通过").encode();
        }
        try {
            return pull.op() == SupportFrame.OP_MANIFEST
                    ? handleManifest(pull)
                    : handleFragment(pull);
        } catch (Exception e) {
            log.warn("[support] 处理失败: objectId={} op={} err={}", pull.objectId(), pull.op(), e.getMessage(), e);
            return SupportFrame.PullResponse.error(SupportFrame.STATUS_ERROR, "处理失败: " + e.getMessage()).encode();
        }
    }

    private byte[] handleManifest(SupportFrame.PullRequest pull) {
        SupportManifest manifest = store.current(pull.objectId());
        if (manifest == null) {
            return SupportFrame.PullResponse.error(SupportFrame.STATUS_NOT_FOUND,
                    "对象不存在: " + pull.objectId()).encode();
        }
        if (pull.knownVersion() >= manifest.version()) {
            return SupportFrame.PullResponse.notChanged().encode();
        }
        SupportManifest signed = signedManifest(manifest);
        return SupportFrame.PullResponse.manifestOk(signed).encode();
    }

    private byte[] handleFragment(SupportFrame.PullRequest pull) {
        SupportManifest manifest = store.current(pull.objectId());
        if (manifest == null) {
            return SupportFrame.PullResponse.error(SupportFrame.STATUS_NOT_FOUND,
                    "对象不存在: " + pull.objectId()).encode();
        }
        // 分片按清单版本下发：请求版本与当前版本不一致即整代失效，防新旧混拼
        if (pull.knownVersion() != manifest.version()) {
            return SupportFrame.PullResponse.error(SupportFrame.STATUS_NOT_CHANGED,
                    "版本已变更，请重新拉取清单: 当前=" + manifest.version() + " 请求=" + pull.knownVersion()).encode();
        }
        SupportFragment fragment = store.fragment(pull.objectId(), manifest.version(), pull.index());
        if (fragment == null) {
            return SupportFrame.PullResponse.error(SupportFrame.STATUS_NOT_FOUND,
                    "分片不存在: index=" + pull.index()).encode();
        }
        return SupportFrame.PullResponse.fragmentOk(fragment).encode();
    }

    private SupportManifest signedManifest(SupportManifest manifest) {
        if (manifestSignSecret.isBlank()) {
            return manifest;
        }
        String signature = SupportAuth.hmacHex(manifestSignSecret, manifest.signContent());
        return manifest.withSignature(signature);
    }
}
