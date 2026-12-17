package com.chua.common.support.task.clean;

import com.chua.common.support.spi.annotations.Spi;

/**
 * 手动触发：不自行驱动，由端点/命令显式调用 {@link CleanFlow#cleanAll()}。
 *
 * @author CH
 * @since 4.0.0.53
 */
@Spi(value = "manual", order = 100)
public class ManualCleanTrigger implements CleanTrigger {

    @Override
    public String name() {
        return "manual";
    }
}
