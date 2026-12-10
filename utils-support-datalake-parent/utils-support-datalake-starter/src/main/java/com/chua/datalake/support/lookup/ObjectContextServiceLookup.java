package com.chua.datalake.support.lookup;

import com.chua.common.support.objects.ObjectContext;

import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * 基于轻量 IoC 容器 {@link ObjectContext} 的查找。
 *
 * @author CH
 * @since 4.0.0.51
 */
public class ObjectContextServiceLookup implements ServiceLookup {

    /**
     * 对象容器。
     */
    private final ObjectContext context;

    /**
     * 构造查找器。
     *
     * @param context 对象容器
     */
    public ObjectContextServiceLookup(ObjectContext context) {
        this.context = context;
    }

    @Override
    public <T> List<T> getServices(Class<T> type) {
        if (context == null) {
            return Collections.emptyList();
        }
        Collection<T> beans = context.getBeanOfTypeCollection(type);
        return beans == null || beans.isEmpty() ? Collections.emptyList() : List.copyOf(beans);
    }
}
