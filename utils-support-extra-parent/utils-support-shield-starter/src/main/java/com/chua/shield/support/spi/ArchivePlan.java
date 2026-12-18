package com.chua.shield.support.spi;

import java.util.List;

/**
 * 归档形态处理计划：真实主类 + 展平后的逻辑条目列表。
 *
 * @param realMain 由引导器反射调用的主类
 * @param entries  待保护/保留的条目，已按目标 jar 的类路径布局展开
 */
public record ArchivePlan(String realMain, List<ShieldEntry> entries) {
}
