package com.chua.captcha.verify;

/**
 * 第三方人机验证（验证码）服务端校验 SPI。
 *
 * <p>每个实现对应一家服务商，别名经 {@code META-INF/extensions} 索引注册，
 * 通过门户 {@link CaptchaVerifiers} 按名取用。实现必须无状态（配置由方法参数传入），
 * 允许无参构造，便于 {@code ServiceProvider} 实例化。</p>
 *
 * <p>本接口只负责「把前端拿到的一次性凭证换成服务商的服务端校验结论」，
 * 不含验证码出题、前端渲染与登录业务；登录/发信前置校验归 spring 侧。</p>
 *
 * @author CH
 * @since 4.0.0
 */
public interface CaptchaVerifier {

    /**
     * 服务商别名（小写，与 SPI 索引别名一致）。
     *
     * @return 别名
     */
    String provider();

    /**
     * 服务端校验一次性凭证。
     *
     * @param request 校验请求（凭证与客户端 IP）
     * @param config  服务商配置（密钥、地址、超时、代理）
     * @return 校验结果；凭证为空时返回失败结果，不请求服务商
     */
    CaptchaVerifyResult verify(CaptchaVerifyRequest request, CaptchaVerifyConfig config);
}
