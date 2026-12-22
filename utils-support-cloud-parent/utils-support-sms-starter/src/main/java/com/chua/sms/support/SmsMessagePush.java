package com.chua.sms.support;

import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.spi.annotations.SpiDescribe;
import com.chua.common.support.spi.annotations.SpiParam;
import com.chua.common.support.task.message.MessageEnvironment;
import com.chua.common.support.task.message.MessagePush;
import com.chua.common.support.task.message.MessageRequest;
import com.chua.common.support.task.message.MessageResponse;
import com.chua.common.support.task.message.MessageTemplateRenderer;
import com.chua.common.support.task.message.TemplateInfo;
import com.chua.common.support.utils.StringUtils;
import org.dromara.sms4j.api.SmsBlend;
import org.dromara.sms4j.api.entity.SmsResponse;
import org.dromara.sms4j.provider.config.BaseConfig;
import org.dromara.sms4j.provider.factory.BaseProviderFactory;
import org.dromara.sms4j.provider.factory.ProviderFactoryHolder;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;

/**
 * 短信推送实现（sms4j 多厂商门面）
 *
 * <p>本模块是 {@link MessagePush} 在短信通道上的唯一实现：具体的运营商对接交给
 * <a href="https://gitee.com/dromara/sms4j">sms4j</a>，不再按厂商各写一份
 * {@code MessagePush}。所有厂商实现都随 {@code sms4j-provider} 一起提供，切换厂商只改配置。</p>
 *
 * <h3>环境配置（{@link MessageEnvironment}）</h3>
 * <pre>
 *   sms.supplier      服务商（alibaba / tencent / baidu / huawei / yunpian / ...，默认 alibaba）
 *   sms.accessKey     账号 AccessKeyId（腾讯云即 SecretId）
 *   sms.secretKey     账号 AccessKeySecret
 *   sms.signName      短信签名
 *   sms.templateCode  默认模板编码（请求未指定 templateId 时使用）
 *   sms.appId         短信应用 ID（腾讯云 / 华为云等 SdkAppId）
 *   sms.regionId      地域（阿里云 regionId；无 regionId 的厂商写入 territory）
 *   sms.&lt;属性&gt;       其它厂商参数按 camelCase 直写配置对象（如 sms.requestUrl / sms.sender）
 * </pre>
 *
 * <h3>发送语义</h3>
 * <ul>
 *   <li>请求带 {@code templateId}（或环境 {@code sms.templateCode}）时走模板下发，
 *       参数取 {@link MessageRequest#getTemplateParams()}；</li>
 *   <li>没有模板但带 {@code content} 时走厂商固定模板，{@code content} 作为模板变量；</li>
 *   <li>两者都没有时抛 {@link IllegalArgumentException}——国内短信必须使用运营商模板。</li>
 * </ul>
 *
 * <p><b>为什么不走 {@code SmsFactory}：</b>{@code SmsFactory#createSmsBlend} 会把实例注册进
 * 进程级 {@code BLENDS} 与负载均衡表，而 {@code MessagePush} 是按发送调用创建的短生命周期对象，
 * 逐次注册会无界累积。本实现直接经 {@link ProviderFactoryHolder} 取厂商工厂创建实例，
 * 按环境指纹缓存在本对象内。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("sms")
@SpiDescribe(
        value = "短信推送(sms4j)",
        type = "SMS",
        desc = "基于 sms4j 统一对接阿里云/腾讯云/百度云/华为云等短信服务商",
        optional = {
                @SpiParam(value = "sms.supplier", desc = "服务商标识", type = "String"),
                @SpiParam(value = "sms.accessKey", desc = "账号 AccessKeyId", type = "String"),
                @SpiParam(value = "sms.secretKey", desc = "账号 AccessKeySecret", type = "String"),
                @SpiParam(value = "sms.signName", desc = "短信签名", type = "String"),
                @SpiParam(value = "sms.templateCode", desc = "默认模板编码", type = "String"),
                @SpiParam(value = "sms.appId", desc = "短信应用 ID", type = "String")
        }
)
@Slf4j
public class SmsMessagePush implements MessagePush {

    /**
     * 推送渠道标识
     */
    public static final String PROVIDER = "sms";

    /**
     * 配置键前缀
     */
    private static final String PREFIX = "sms.";

    /**
     * 备用配置键前缀
     */
    private static final String ALT_PREFIX = "sms4j.";

    /**
     * 默认服务商（未配置 sms.supplier 时）
     */
    private static final String DEFAULT_SUPPLIER = "alibaba";

    /**
     * 统一映射到 BaseConfig 公共属性的键（剩余键按 setter 名直写厂商配置）
     */
    private static final Set<String> COMMON_PROPERTIES = Set.of(
            "accessKeyId", "accessKeySecret", "signature", "templateId", "sdkAppId",
            "regionId", "territory", "configId", "weight", "proxy", "timeout", "maxRetries", "retryInterval");

    /**
     * 响应体里可能承载消息标识的键
     */
    private static final List<String> MESSAGE_ID_KEYS = List.of(
            "messageId", "message_id", "bizId", "biz_id", "BizId", "serialNo", "serial_no",
            "requestId", "request_id", "msgId", "msg_id", "taskId", "task_id");

    /**
     * 响应体里可能承载错误说明的键
     */
    private static final List<String> ERROR_KEYS = List.of(
            "message", "Message", "msg", "Msg", "errmsg", "errMsg", "error", "errorMessage", "detail");

    /**
     * 厂商工厂只需注册一次
     */
    private static final AtomicBoolean FACTORIES_REGISTERED = new AtomicBoolean(false);

    /**
     * 消息环境
     */
    private final MessageEnvironment environment;

    /**
     * 模板映射（sms4j 不提供模板枚举，仅保留手工登记项）
     */
    private final Map<String, TemplateInfo> templates = new ConcurrentHashMap<>();

    /**
     * 已创建的通道
     */
    private volatile SmsBlend blend;

    /**
     * 创建通道时的环境指纹
     */
    private volatile int blendFingerprint;

    /**
     * 创建 sms 消息push 实例
     */
    public SmsMessagePush() {
        this(new MessageEnvironment());
    }

    /**
     * 创建 sms 消息push 实例
     *
     * @param environment 环境
     */
    public SmsMessagePush(MessageEnvironment environment) {
        this.environment = environment == null ? new MessageEnvironment() : environment;
    }

    /**
     * 获取提供者
     */
    @Override
    public String getProvider() {
        return PROVIDER;
    }

    /**
     * 发送短信
     *
     * @param request 请求
     * @return 消息响应
     * @throws Exception 发送失败时抛出
     */
    @Override
    public MessageResponse send(MessageRequest request) throws Exception {
        if (request == null || StringUtils.isBlank(request.getTo())) {
            throw new IllegalArgumentException("接收人不能为空");
        }
        long start = System.currentTimeMillis();
        Map<String, String> params = templateParams(request);
        String phone = request.getTo().trim();
        String requestTemplateId = StringUtils.trimToNull(request.getTemplateId());
        String mode = request.getExtra() == null ? null : String.valueOf(request.getExtra().get("sms.mode"));
        boolean contentMode = "content".equalsIgnoreCase(mode)
                || (!"template".equalsIgnoreCase(mode) && requestTemplateId == null
                && StringUtils.isNotBlank(request.getContent()));

        SmsResponse response;
        if (contentMode) {
            // 自有内容：先做占位符替换（${var} / {{var}}），再按厂商自由文本/固定模板下发
            String content = MessageTemplateRenderer.render(request.getContent(), params);
            if (StringUtils.isBlank(content)) {
                throw new IllegalArgumentException("短信内容为空：请提供 content 或 templateId");
            }
            response = blend().sendMessage(phone, content);
        } else {
            String templateId = requestTemplateId == null
                    ? StringUtils.trimToNull(environment.get(PREFIX + "templateCode"))
                    : requestTemplateId;
            if (StringUtils.isBlank(templateId)) {
                throw new IllegalArgumentException("短信缺少模板：请提供 templateId（模板ID）或 content（自有内容）");
            }
            response = blend().sendMessage(phone, templateId, renderParams(params));
        }

        long duration = System.currentTimeMillis() - start;
        boolean success = response != null && response.isSuccess();
        Object data = response == null ? null : response.getData();
        MessageResponse.Builder builder = MessageResponse.builder()
                .success(success)
                .durationMillis(duration)
                .data(dataMap(data));
        if (success) {
            builder.messageId(messageIdOf(data));
        } else {
            builder.errorMessage(errorOf(data));
        }
        return builder.build();
    }

    /**
     * 获取模板列表
     *
     * <p>sms4j 只做下发，不提供运营商模板枚举接口；需要模板清单时由调用方按厂商控制台手工登记。</p>
     *
     * @return 模板列表（手工登记项）
     */
    @Override
    public List<TemplateInfo> listTemplates() {
        return new ArrayList<>(templates.values());
    }

    /**
     * 根据 标识 获取模板
     *
     * @param templateId 模板 标识
     * @return 模板信息，不存在返回 空
     */
    @Override
    public TemplateInfo getTemplate(String templateId) {
        return templates.get(templateId);
    }

    /**
     * 取（或按当前环境重建）短信通道
     *
     * @return 短信通道
     */
    private SmsBlend blend() {
        int fingerprint = fingerprint();
        SmsBlend current = blend;
        if (current != null && fingerprint == blendFingerprint) {
            return current;
        }
        synchronized (this) {
            if (blend != null && fingerprint == blendFingerprint) {
                return blend;
            }
            blend = createBlend();
            blendFingerprint = fingerprint;
            return blend;
        }
    }

    /**
     * 按当前环境创建短信通道
     *
     * @return 短信通道
     */
    private SmsBlend createBlend() {
        registerFactories();
        String supplier = resolveSupplier();
        BaseProviderFactory<? extends SmsBlend, ?> factory = ProviderFactoryHolder.requireForSupplier(supplier);
        if (factory == null) {
            throw new IllegalArgumentException("不支持的短信服务商: " + supplier
                    + "（请配置 sms.supplier，如 alibaba / tencent / baidu / huawei）");
        }
        BaseConfig config = newConfig(factory);
        applyEnvironment(config);
        return createSms(factory, config);
    }

    /**
     * 实例化厂商配置对象
     *
     * @param factory 厂商工厂
     * @return 厂商配置
     */
    private BaseConfig newConfig(BaseProviderFactory<? extends SmsBlend, ?> factory) {
        Class<?> configClass = factory.getConfigClass();
        if (configClass == null) {
            throw new IllegalStateException("短信厂商未声明配置类型: " + factory.getSupplier());
        }
        try {
            Constructor<?> constructor = ReflectUtils.getDeclaredConstructorChecked(configClass);
            return (BaseConfig) ReflectUtils.newInstance(constructor);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("短信配置初始化失败: " + configClass.getName(), e);
        }
    }

    /**
     * 创建厂商短信实现
     *
     * @param factory 厂商工厂
     * @param config  厂商配置
     * @return 短信通道
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private SmsBlend createSms(BaseProviderFactory<? extends SmsBlend, ?> factory, BaseConfig config) {
        return ((BaseProviderFactory) factory).createSms(config);
    }

    /**
     * 把环境配置写入厂商配置对象
     *
     * @param config 厂商配置
     */
    private void applyEnvironment(BaseConfig config) {
        Map<String, String> properties = environment.getAll();
        setString(config, "accessKeyId", firstNonBlank(
                properties.get(PREFIX + "accessKeyId"),
                properties.get(PREFIX + "accessKey"),
                properties.get(PREFIX + "secretId")));
        setString(config, "accessKeySecret", firstNonBlank(
                properties.get(PREFIX + "accessKeySecret"),
                properties.get(PREFIX + "secretKey")));
        setString(config, "signature", firstNonBlank(
                properties.get(PREFIX + "signName"),
                properties.get(PREFIX + "signature")));
        setString(config, "templateId", firstNonBlank(
                properties.get(PREFIX + "templateCode"),
                properties.get(PREFIX + "templateId")));
        setString(config, "sdkAppId", firstNonBlank(
                properties.get(PREFIX + "appId"),
                properties.get(PREFIX + "sdkAppId")));
        String region = firstNonBlank(properties.get(PREFIX + "regionId"), properties.get(PREFIX + "region"));
        setString(config, "regionId", region);
        setString(config, "territory", region);
        setString(config, "configId", properties.get(PREFIX + "configId"));

        for (Map.Entry<String, String> entry : properties.entrySet()) {
            String property = propertyOf(entry.getKey());
            if (property == null || COMMON_PROPERTIES.contains(property) || StringUtils.isBlank(entry.getValue())) {
                continue;
            }
            setProperty(config, property, entry.getValue());
        }
    }

    /**
     * 解析服务商标识
     *
     * @return 规范化后的服务商标识
     */
    private String resolveSupplier() {
        String raw = firstNonBlank(
                environment.get(PREFIX + "supplier"),
                environment.get(PREFIX + "provider"),
                environment.get(PREFIX + "vendor"));
        if (StringUtils.isBlank(raw)) {
            return DEFAULT_SUPPLIER;
        }
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if (value.contains("ali") || value.contains("阿里")) {
            return "alibaba";
        }
        if (value.contains("tencent") || value.contains("qcloud") || value.contains("腾讯")) {
            return "tencent";
        }
        if (value.contains("baidu") || value.contains("百度")) {
            return "baidu";
        }
        if (value.contains("huawei") || value.contains("华为")) {
            return "huawei";
        }
        return value.replace('-', '_');
    }

    /**
     * 环境指纹（用于判断配置是否变化）
     *
     * @return 指纹
     */
    private int fingerprint() {
        return new TreeMap<>(environment.getAll()).hashCode();
    }

    /**
     * 从配置键取属性名
     *
     * <p>支持 {@code sms.requestUrl}、{@code sms.request-url}、{@code sms4j.sender} 三种写法。</p>
     *
     * @param key 配置键
     * @return 属性名（camelCase）；非本模块前缀返回 {@code null}
     */
    private static String propertyOf(String key) {
        String raw;
        if (key.startsWith(PREFIX)) {
            raw = key.substring(PREFIX.length());
        } else if (key.startsWith(ALT_PREFIX)) {
            raw = key.substring(ALT_PREFIX.length());
        } else {
            return null;
        }
        if (raw.isEmpty()) {
            return null;
        }
        StringBuilder builder = new StringBuilder(raw.length());
        boolean upper = false;
        for (int i = 0; i < raw.length(); i++) {
            char current = raw.charAt(i);
            if (current == '-' || current == '_' || current == '.') {
                upper = true;
                continue;
            }
            builder.append(upper ? Character.toUpperCase(current) : current);
            upper = false;
        }
        return builder.toString();
    }

    /**
     * 写字符串属性（无对应 setter 时静默跳过）
     *
     * @param config 厂商配置
     * @param name   属性名
     * @param value  值
     */
    private static void setString(BaseConfig config, String name, String value) {
        if (StringUtils.isBlank(value)) {
            return;
        }
        setProperty(config, name, value);
    }

    /**
     * 按键名写配置属性，按 String / Integer / int / Boolean / boolean 依次尝试
     *
     * @param config 厂商配置
     * @param name   属性名
     * @param value  原始值
     * @return 是否写入成功
     */
    private static boolean setProperty(BaseConfig config, String name, String value) {
        if (StringUtils.isBlank(name) || StringUtils.isBlank(value)) {
            return false;
        }
        String setter = "set" + Character.toUpperCase(name.charAt(0)) + name.substring(1);
        Class<?> type = config.getClass();
        if (ReflectUtils.findMethod(type, setter, String.class) != null) {
            ReflectUtils.invoke(config, setter, Object.class, new Class<?>[]{String.class}, value);
            return true;
        }
        Object converted = convert(value, Integer.class);
        if (converted != null) {
            if (ReflectUtils.findMethod(type, setter, Integer.class) != null) {
                ReflectUtils.invoke(config, setter, Object.class, new Class<?>[]{Integer.class}, converted);
                return true;
            }
            if (ReflectUtils.findMethod(type, setter, int.class) != null) {
                ReflectUtils.invoke(config, setter, Object.class, new Class<?>[]{int.class}, converted);
                return true;
            }
        }
        converted = convert(value, Boolean.class);
        if (converted != null) {
            if (ReflectUtils.findMethod(type, setter, Boolean.class) != null) {
                ReflectUtils.invoke(config, setter, Object.class, new Class<?>[]{Boolean.class}, converted);
                return true;
            }
            if (ReflectUtils.findMethod(type, setter, boolean.class) != null) {
                ReflectUtils.invoke(config, setter, Object.class, new Class<?>[]{boolean.class}, converted);
                return true;
            }
        }
        log.debug("短信厂商配置无对应属性，已忽略: {}.{}", type.getSimpleName(), name);
        return false;
    }

    /**
     * 值转换
     *
     * @param value 原始值
     * @param type  目标类型
     * @return 转换结果；失败返回 {@code null}
     */
    private static Object convert(String value, Class<?> type) {
        try {
            if (Integer.class.equals(type)) {
                return Integer.valueOf(value.trim());
            }
            if (Boolean.class.equals(type)) {
                String text = value.trim();
                if ("true".equalsIgnoreCase(text) || "1".equals(text)) {
                    return Boolean.TRUE;
                }
                if ("false".equalsIgnoreCase(text) || "0".equals(text)) {
                    return Boolean.FALSE;
                }
                return null;
            }
        } catch (NumberFormatException e) {
            return null;
        }
        return null;
    }

    /**
     * 模板参数（保持插入顺序）
     *
     * @param request 请求
     * @return 模板参数
     */
    private static LinkedHashMap<String, String> templateParams(MessageRequest request) {
        LinkedHashMap<String, String> params = new LinkedHashMap<>();
        if (request.getTemplateParams() != null) {
            params.putAll(request.getTemplateParams());
        }
        return params;
    }

    /**
     * 渲染模板参数里的占位符（模板 ID 模式）
     *
     * <p>部分调用方把参数拼成 {@code ${base}/${code}} 这类引用，这里按同一变量表单次展开，
     * 运营商模板收到的已是最终值；未解析的占位符原样保留。</p>
     *
     * @param params 模板参数
     * @return 渲染后的参数（保持原顺序）
     */
    private static LinkedHashMap<String, String> renderParams(Map<String, String> params) {
        LinkedHashMap<String, String> resolved = new LinkedHashMap<>(params.size());
        for (Map.Entry<String, String> entry : params.entrySet()) {
            resolved.put(entry.getKey(), MessageTemplateRenderer.render(entry.getValue(), params));
        }
        return resolved;
    }

    /**
     * 提取消息标识
     *
     * @param data 厂商原返回体
     * @return 消息标识；取不到返回 {@code null}
     */
    private static String messageIdOf(Object data) {
        if (data instanceof Map<?, ?> map) {
            for (String key : MESSAGE_ID_KEYS) {
                Object value = map.get(key);
                if (value != null) {
                    return String.valueOf(value);
                }
            }
        }
        return null;
    }

    /**
     * 提取失败原因
     *
     * @param data 厂商原返回体
     * @return 失败说明
     */
    private static String errorOf(Object data) {
        if (data instanceof Map<?, ?> map) {
            for (String key : ERROR_KEYS) {
                Object value = map.get(key);
                if (value != null) {
                    return String.valueOf(value);
                }
            }
        }
        return data == null ? "短信通道返回失败" : String.valueOf(data);
    }

    /**
     * 原返回体转扩展数据
     *
     * @param data 厂商原返回体
     * @return 扩展数据
     */
    private static Map<String, Object> dataMap(Object data) {
        if (data == null) {
            return null;
        }
        if (data instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                result.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            return result;
        }
        Map<String, Object> result = new LinkedHashMap<>(1);
        result.put("raw", String.valueOf(data));
        return result;
    }

    /**
     * 取第一个非空字符串
     *
     * @param values 候选值
     * @return 第一个非空值；全部为空返回 {@code null}
     */
    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (StringUtils.isNotBlank(value)) {
                return value;
            }
        }
        return null;
    }

    /**
     * 注册 sms4j 内置厂商工厂（进程内只注册一次）
     *
     * <p>{@code ProviderFactoryHolder} 自身不做任何注册，sms4j 的 Spring 装配也是逐个注册；
     * 本模块不依赖 Spring，因此在这里显式登记。京东云需要额外的 {@code jdcloud sdk}，不登记。</p>
     */
    private static void registerFactories() {
        if (!FACTORIES_REGISTERED.compareAndSet(false, true)) {
            return;
        }
        ProviderFactoryHolder.registerFactory(org.dromara.sms4j.aliyun.config.AlibabaFactory.instance());
        ProviderFactoryHolder.registerFactory(org.dromara.sms4j.baidu.config.BaiduFactory.instance());
        ProviderFactoryHolder.registerFactory(org.dromara.sms4j.budingyun.config.BudingV2Factory.instance());
        ProviderFactoryHolder.registerFactory(org.dromara.sms4j.chuanglan.config.ChuangLanFactory.instance());
        ProviderFactoryHolder.registerFactory(org.dromara.sms4j.cloopen.config.CloopenFactory.instance());
        ProviderFactoryHolder.registerFactory(org.dromara.sms4j.ctyun.config.CtyunFactory.instance());
        ProviderFactoryHolder.registerFactory(org.dromara.sms4j.danmi.config.DanMiFactory.instance());
        ProviderFactoryHolder.registerFactory(org.dromara.sms4j.dingzhong.config.DingZhongFactory.instance());
        ProviderFactoryHolder.registerFactory(org.dromara.sms4j.emay.config.EmayFactory.instance());
        ProviderFactoryHolder.registerFactory(org.dromara.sms4j.huawei.config.HuaweiFactory.instance());
        ProviderFactoryHolder.registerFactory(org.dromara.sms4j.huyi.config.HuYiFactory.instance());
        ProviderFactoryHolder.registerFactory(org.dromara.sms4j.jg.config.JgFactory.instance());
        ProviderFactoryHolder.registerFactory(org.dromara.sms4j.lianlu.config.LianLuFactory.instance());
        ProviderFactoryHolder.registerFactory(org.dromara.sms4j.luosimao.config.LuoSiMaoFactory.instance());
        ProviderFactoryHolder.registerFactory(org.dromara.sms4j.mas.config.MasFactory.instance());
        ProviderFactoryHolder.registerFactory(org.dromara.sms4j.montnets.config.MontnetsFactory.instance());
        ProviderFactoryHolder.registerFactory(org.dromara.sms4j.netease.config.NeteaseFactory.instance());
        ProviderFactoryHolder.registerFactory(org.dromara.sms4j.qiniu.config.QiNiuFactory.instance());
        ProviderFactoryHolder.registerFactory(org.dromara.sms4j.submail.config.SubMailFactory.instance());
        ProviderFactoryHolder.registerFactory(org.dromara.sms4j.tencent.config.TencentFactory.instance());
        ProviderFactoryHolder.registerFactory(org.dromara.sms4j.unisms.config.UniFactory.instance());
        ProviderFactoryHolder.registerFactory(org.dromara.sms4j.yixintong.config.YiXintongFactory.instance());
        ProviderFactoryHolder.registerFactory(org.dromara.sms4j.yunpian.config.YunPianFactory.instance());
        ProviderFactoryHolder.registerFactory(org.dromara.sms4j.zhutong.config.ZhutongFactory.instance());
    }
}
