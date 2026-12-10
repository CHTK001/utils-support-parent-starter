package com.chua.asynctask.pipeline;

import com.chua.asynctask.runtime.TaskContext;
import com.chua.asynctask.spi.TaskChain;
import com.chua.asynctask.spi.TaskFilter;
import com.chua.asynctask.spi.TaskHandler;
import com.chua.asynctask.spi.TaskResult;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 任务过滤器链。
 *
 * <p>与 Servlet Filter 同构：{@link TaskFilter#doFilter} 里不调用 {@code chain.doFilter}
 * 即短路，结果通过 {@link TaskContext#result(TaskResult)} 传出。过滤器抛错默认按任务失败处理，
 * 除非该过滤器的 {@link TaskFilter#onError} 返回 true（已消化）。</p>
 *
 * @param id      链标识
 * @param filters 过滤器（构造时按 order 稳定排序）
 * @param enabled 是否启用
 * @since 4.0.0.51
 * @author CH
 */
public record TaskPipeline(String id, List<TaskFilter> filters, boolean enabled) {

    /**
     * 默认链标识。
     */
    public static final String DEFAULT_ID = "default";

    /**
     * 紧凑构造器：稳定排序并做防御拷贝。
     */
    public TaskPipeline {
        List<TaskFilter> ordered = new ArrayList<>(filters == null ? List.of() : filters);
        ordered.sort(Comparator.comparingInt(TaskFilter::order));
        filters = List.copyOf(ordered);
    }

    /**
     * 空链（直接调处理器）。
     *
     * @return 链
     */
    public static TaskPipeline empty() {
        return new TaskPipeline(DEFAULT_ID, List.of(), true);
    }

    /**
     * 执行过滤器链并调用处理器。
     *
     * @param context 上下文
     * @param handler 处理器
     * @return 处理器结果
     * @throws Exception 执行失败
     */
    public TaskResult invoke(TaskContext context, TaskHandler handler) throws Exception {
        if (!enabled || filters.isEmpty()) {
            TaskResult result = handler.execute(context);
            context.result(result);
            return result;
        }
        new Chain(filters, 0, handler).doFilter(context);
        return context.result();
    }

    /**
     * 链的实现。
     *
     * @since 4.0.0.51
     * @author CH
     */
    private static final class Chain implements TaskChain {

        /**
         * 过滤器
         */
        private final List<TaskFilter> filters;

        /**
         * 当前位置
         */
        private final int index;

        /**
         * 终点处理器
         */
        private final TaskHandler handler;

        /**
         * 构造。
         *
         * @param filters 过滤器
         * @param index   当前位置
         * @param handler 终点处理器
         */
        private Chain(List<TaskFilter> filters, int index, TaskHandler handler) {
            this.filters = filters;
            this.index = index;
            this.handler = handler;
        }

        /**
         * 继续执行。
         *
         * @param context 上下文
         * @throws Exception 下游失败
         */
        @Override
        public void doFilter(TaskContext context) throws Exception {
            int cursor = index;
            while (cursor < filters.size() && !filters.get(cursor).supports(context)) {
                cursor++;
            }
            if (cursor >= filters.size()) {
                context.result(handler.execute(context));
                return;
            }
            TaskFilter filter = filters.get(cursor);
            TaskChain next = new Chain(filters, cursor + 1, handler);
            filter.before(context);
            try {
                filter.doFilter(context, next);
            } catch (Throwable error) {
                if (!filter.onError(context, error)) {
                    if (error instanceof Exception exception) {
                        throw exception;
                    }
                    throw new com.chua.asynctask.exception.TaskException(error.getMessage(), error);
                }
            } finally {
                filter.after(context);
            }
        }
    }
}
