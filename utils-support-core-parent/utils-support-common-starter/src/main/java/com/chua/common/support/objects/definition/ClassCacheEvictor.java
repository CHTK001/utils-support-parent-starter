package com.chua.common.support.objects.definition;

import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.utils.ClassUtils;

/**
 * 类缓存总清口（类卸载收口）：一次清掉 ReflectUtils 句柄桶、ClassUtils 元数据表与
 * 定义层静态缓存。单表弱键挡不住值回边（Method/Field/句柄反向持有目标类），
 * 动态类卸载必须走本口而非只调单张表。
 */
public final class ClassCacheEvictor {

    private ClassCacheEvictor() {
    }

    public static void evict(Class<?> type) {
        if (type == null) {
            return;
        }
        ReflectUtils.evict(type);
        ClassUtils.evictClassCaches(type);
        AbstractBeanDefinition.evictClassCaches(type);
    }
}
