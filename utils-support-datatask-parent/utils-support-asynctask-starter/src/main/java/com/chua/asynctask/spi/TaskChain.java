package com.chua.asynctask.spi;

import com.chua.asynctask.runtime.TaskContext;

/**
 * 过滤器链。
 *
 * @since 4.0.0.51
 * @author CH
 */
public interface TaskChain {

    /**
     * 继续执行下一个过滤器，链末执行处理器。
     *
     * @param context 上下文
     * @throws Exception 下游失败
     */
    void doFilter(TaskContext context) throws Exception;
}
