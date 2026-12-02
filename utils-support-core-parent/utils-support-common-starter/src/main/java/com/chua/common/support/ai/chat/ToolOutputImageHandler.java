package com.chua.common.support.ai.chat;

import com.chua.common.support.spi.ServiceProvider;

import java.util.List;
import java.util.Locale;

/**
 * 工具结果图片处理门户（function_call_output 里的 {@code input_image}）。
 *
 * <p>同一个工具结果，不同模型/网关的接受度不同：Responses 协议的
 * {@code function_call_output} 有的只接受文本 content parts（如 aidock 网关会直接报
 * {@code function_call_output only supports text content parts; got part type 'input_image'}），
 * 有的支持内联图片，还有的只允许把图片放进后续 user 消息。这个门户把「怎么处理」从调用方
 * 抽出来，按实现名切换，不把某一家网关的限制写死进客户端。</p>
 *
 * <p>实现按 SPI 名称注册：</p>
 * <ul>
 *   <li>{@code text}（默认，{@link TextToolOutputImageHandler}）：图片改写成文字占位，
 *       任何模型/网关都能接受；</li>
 *   <li>{@code follow-up-user}（{@link FollowUpToolOutputImageHandler}）：工具结果只留文字，
 *       图片移到紧随其后的 user 消息；</li>
 *   <li>{@code inline}（{@link InlineToolOutputImageHandler}）：保留 {@code input_image}
 *       content parts，仅用于确认上游支持内联图片的模型。</li>
 * </ul>
 *
 * <p>配置：{@code -Dplugin.ai.tool-output-image.handler=<name>}，未配置时用
 * {@link #DEFAULT_NAME}。取实例只走 {@link #create()} / {@link #create(String)}，
 * SPI 缺失时直接实例化默认实现兜底，不能因为索引缺失让工具结果整体发不出去。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface ToolOutputImageHandler {

    /**
     * 默认实现名：图片转文字占位。
     */
    String DEFAULT_NAME = "text";

    /**
     * 选择实现的系统属性名。
     */
    String CONFIG_PROPERTY = "plugin.ai.tool-output-image.handler";

    /**
     * 实现名。
     *
     * @return SPI 实现名
     */
    String name();

    /**
     * 目标模型是否接受在工具结果里内联图片。
     *
     * <p>返回 {@code true} 时调用方应原样保留图片 content parts；返回 {@code false}
     * 时调用方使用 {@link #adapt(Context)} 的结果。</p>
     *
     * @return 支持内联返回 {@code true}
     */
    boolean supportsInlineImage();

    /**
     * 归一化工具结果。
     *
     * @param context 工具结果上下文，不允许为 {@code null}
     * @return 归一化后的文本与需要另行附加的图片
     */
    Result adapt(Context context);

    /**
     * 工具结果中的一张图片。
     *
     * @param url      图片地址（http(s)/data URI），不允许为空
     * @param mimeType MIME 类型，未知时为 {@code null}
     */
    record Image(String url, String mimeType) {
    }

    /**
     * 归一化上下文。
     *
     * @param toolName 工具名，未知时为 {@code null}
     * @param callId   工具调用标识，未知时为 {@code null}
     * @param text     工具结果文字部分，可能为空串
     * @param images   工具结果图片，按原顺序
     * @param model    目标模型，未知时为 {@code null}
     */
    record Context(String toolName, String callId, String text, List<Image> images, String model) {

        /**
         * 紧凑构造器：图片列表防御性拷贝，空值归一为空列表。
         */
        public Context {
            images = images == null ? List.of() : List.copyOf(images);
            text = text == null ? "" : text;
        }
    }

    /**
     * 归一化结果。
     *
     * @param text           工具结果应发送的文字
     * @param followUpImages 需要作为后续 user 消息附加的图片，不需要时为空列表
     */
    record Result(String text, List<Image> followUpImages) {

        /**
         * 紧凑构造器：保证列表非空且不可变。
         */
        public Result {
            text = text == null ? "" : text;
            followUpImages = followUpImages == null ? List.of() : List.copyOf(followUpImages);
        }
    }

    /**
     * 取配置的实现；未配置时取默认实现。
     *
     * @return 处理器实例，永不为 {@code null}
     */
    static ToolOutputImageHandler create() {
        return create(System.getProperty(CONFIG_PROPERTY));
    }

    /**
     * 按名称取实现；未注册时回落默认实现。
     *
     * @param name 实现名，可为 {@code null}
     * @return 处理器实例，永不为 {@code null}
     */
    static ToolOutputImageHandler create(String name) {
        String resolved = name == null || name.isBlank() ? DEFAULT_NAME : name.trim().toLowerCase(Locale.ROOT);
        ToolOutputImageHandler handler = ServiceProvider.of(ToolOutputImageHandler.class).getExtension(resolved);
        if (handler == null && !DEFAULT_NAME.equals(resolved)) {
            handler = ServiceProvider.of(ToolOutputImageHandler.class).getExtension(DEFAULT_NAME);
        }
        return handler == null ? new TextToolOutputImageHandler() : handler;
    }

    /**
     * 按配置归一化一次工具结果。
     *
     * <p>没有图片时原样返回，不触发 SPI 查询；调用方只在 {@code !supportsInlineImage()}
     * 时使用本方法的结果。</p>
     *
     * @param context 工具结果上下文
     * @return 归一化结果
     */
    static Result normalize(Context context) {
        if (context == null || context.images().isEmpty()) {
            return new Result(context == null ? "" : context.text(), List.of());
        }
        return create().adapt(context);
    }
}
