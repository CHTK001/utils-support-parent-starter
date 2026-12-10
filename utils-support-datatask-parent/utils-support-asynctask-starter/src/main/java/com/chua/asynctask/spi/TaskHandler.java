package com.chua.asynctask.spi;

import com.chua.asynctask.runtime.TaskContext;

/**
 * 任务处理器：业务模块注册执行能力的唯一契约。
 *
 * <p>注册三种形态：</p>
 * <ol>
 *   <li>把实现声明成 Spring Bean，标注 {@code com.chua.asynctask.annotation.AsyncTaskHandler}，
 *       由自动配置扫描注册；</li>
 *   <li>运行期调用 {@link com.chua.asynctask.TaskEngine#register(TaskHandler)}；</li>
 *   <li>提交时通过 {@code TaskSpec.inlineHandler} 内联传入（适配器、脚本任务用）。</li>
 * </ol>
 *
 * <p>同一名称重复注册视为配置错误：启动期直接失败，不做「后者覆盖前者」的静默替换。</p>
 *
 * @since 4.0.0.51
 * @author CH
 */
public interface TaskHandler {

    /**
     * 处理器唯一名称，与 {@code TaskSpec.handler} 对应。
     *
     * @return 名称
     */
    String name();

    /**
     * 执行一次任务。
     *
     * <p>实现应周期性检查 {@link TaskContext#isCancelled()} 或调用
     * {@link TaskContext#throwIfCancelled()}，以便取消与超时能协作退出。</p>
     *
     * @param context 任务上下文（整个任务只有这一份）
     * @return 执行结果，不允许返回 {@code null}
     * @throws Exception 执行失败
     */
    TaskResult execute(TaskContext context) throws Exception;
}
