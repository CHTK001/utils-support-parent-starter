package com.chua.asynctask.runtime;

/**
 * 脚本任务定义（引擎名 + 正文）。
 *
 * <p>引擎由公共 SPI {@code ScriptProvider} 解析，本模块不绑定任何具体引擎；
 * 宿主装了对应 starter（如 {@code utils-support-groovy-starter}）才有该引擎。</p>
 *
 * @param engine 引擎名：{@code groovy} / {@code js} / {@code python} …
 * @param source 脚本正文
 * @since 4.0.0.51
 * @author CH
 */
public record TaskScript(String engine, String source) {

    /**
     * Groovy 脚本。
     *
     * @param source 正文
     * @return 定义
     */
    public static TaskScript groovy(String source) {
        return new TaskScript("groovy", source);
    }

    /**
     * JavaScript 脚本。
     *
     * @param source 正文
     * @return 定义
     */
    public static TaskScript js(String source) {
        return new TaskScript("js", source);
    }
}
