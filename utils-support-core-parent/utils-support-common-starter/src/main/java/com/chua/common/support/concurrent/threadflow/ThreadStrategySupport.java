package com.chua.common.support.concurrent.threadflow;

/**
 * 统一策略判定（执行器、线程作用域、池化对象共用）。
 *
 * <p>{@link ThreadFlow} 的聚合执行器、{@link ThreadScope} 的两个实现
 * （JDK25 / 自研）与 {@link ThreadPool} 共用同一套策略语义，避免多出第二套枚举与第二套判定：
 * 策略枚举只有 {@link ThreadStrategy} 一份，短路与整体判定收口在本类。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
final class ThreadStrategySupport {

    private ThreadStrategySupport() {
    }

    /**
     * 判断当前计数下是否满足提前短路条件（可取消剩余任务）。
     *
     * @param strategy     策略
     * @param successCount 已成功数
     * @param failCount    已失败数
     * @param total        总任务数
     * @param threshold    策略阈值（N_SUCCESS/N_FAIL 为个数，SUCCESS_PERCENT 为百分数）
     * @return true 可提前结束并取消剩余任务
     */
    static boolean canShortCircuit(ThreadStrategy strategy, int successCount, int failCount, int total, int threshold) {
        return switch (strategy) {
            case ANY_SUCCESS -> successCount >= 1;
            case ALL_SUCCESS -> failCount >= 1 || successCount == total;
            case ANY_FAIL -> failCount >= 1;
            case N_FAIL -> failCount >= threshold;
            case N_SUCCESS -> successCount >= threshold;
            // 全部跑完才收口：任何计数都不触发取消（失败也要让其余任务继续）
            case ALL_DONE -> false;
            // 多数决：成功过半（胜）或失败过半（负，已无法过半）时定局
            case MAJORITY -> successCount * 2 > total || failCount * 2 >= total;
            // 百分比：达标（胜）或剩余任务全成功也无法达标（负）时定局
            case SUCCESS_PERCENT -> successCount * 100L >= (long) total * threshold
                    || (successCount + (total - successCount - failCount)) * 100L < (long) total * threshold;
            // 首个落定即收口（由执行器按完成顺序等待，见 AbstractThreadExecutor）
            case FIRST_COMPLETED -> successCount + failCount >= 1;
            default -> false;
        };
    }

    /**
     * 按策略判定整体是否成功。
     *
     * @param strategy     策略
     * @param successCount 成功数
     * @param failCount    失败数
     * @param total        总任务数
     * @param threshold    策略阈值（N_SUCCESS/N_FAIL 为个数，SUCCESS_PERCENT 为百分数）
     * @return true 整体成功
     */
    static boolean evaluate(ThreadStrategy strategy, int successCount, int failCount, int total, int threshold) {
        return switch (strategy) {
            case ANY_SUCCESS -> successCount > 0;
            case ALL_SUCCESS -> successCount == total;
            case ANY_FAIL -> failCount == 0;
            case N_FAIL -> failCount < threshold;
            case N_SUCCESS -> successCount >= threshold;
            case ALL_DONE -> failCount == 0;
            case MAJORITY -> successCount * 2 > total;
            case SUCCESS_PERCENT -> successCount * 100L >= (long) total * threshold;
            case FIRST_COMPLETED -> successCount >= 1;
        };
    }
}
