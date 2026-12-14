package com.chua.common.support.spi;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.collection.SortedArrayList;
import com.chua.common.support.collection.SortedList;
import com.chua.common.support.constant.NameConstant;
import com.chua.common.support.converter.Converter;
import com.chua.common.support.spi.autowire.ServiceAutowire;
import com.chua.common.support.spi.definition.ServiceDefinition;
import com.chua.common.support.spi.resolver.ServiceResolver;
import com.chua.common.support.utils.StringUtils;
import com.chua.common.support.function.NameAware;
import lombok.extern.slf4j.Slf4j;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static com.chua.common.support.constant.CommonConstant.SYMBOL_COLON;
import static com.chua.common.support.constant.CommonConstant.SYMBOL_COMMA;
import static com.chua.common.support.constant.NameConstant.DEFAULT;
import static com.chua.common.support.constant.NameConstant.METHOD_GETTER;
import static com.chua.common.support.spi.definition.ServiceDefinition.COMPARATOR;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;


/**
 * 服务定义查找器
 * <p>
 *     根据名称或类型查找匹配的服务定义
 * </p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
public class ServiceDefinitionFinder {


    /**
     * 默认空服务定义
     */
    public static final ServiceDefinition DEFAULT_DEFINITION = new ServiceDefinition();

    /**
     * 服务定义映射
     */
    private final Map<String, SortedList<ServiceDefinition>> definitions;

    /**
     * 静态解析的未命中缓存。启用动态解析器时不使用负缓存，
     * 避免安装插件之前的查询遮住后来注册的服务。
     */
    private final Set<String> missCache = ConcurrentHashMap.newKeySet();

    /**
     * 自动装配器
     */
    private final ServiceAutowire serviceAutowire;

    /**
     * 是否启用动态解析
     */
    private boolean dynamic = false;
    /**
     * 动态解析器列表
     */
    private List<ServiceResolver> dynamicResolvers;
    /**
     * 动态解析类型
     */
    private Class<?> dynamicType;
    /**
     * 动态解析类加载器
     */
    private ClassLoader dynamicClassLoader;

    /**
     * 构造服务定义查找器
     *
     * @param definitions 服务定义映射
     * @param serviceAutowire 自动装配器
     */
    public ServiceDefinitionFinder(Map<String, SortedList<ServiceDefinition>> definitions,
                                   ServiceAutowire serviceAutowire) {
        this.definitions = definitions;
        this.serviceAutowire = serviceAutowire;
    }

    /**
     * 动态解析器列表（构造期写入后只读；volatile 仅为跨线程可见性兜底）。
     */
    private volatile List<ServiceResolver> dynamicResolversSnapshot;

    /**
     * 设置动态解析器（仅保留 {@link ServiceResolver#isDynamic()} 返回 true 的解析器）。
     * <p>同时保留全量解析器快照供 Provider 惰性初始化按序消费非动态解析器，
     * 避免 Provider 构造后再持有第二份列表。动态标记以构造期快照为准，
     * 与原实现「以 setDynamicResolvers 时刻的 isDynamic 为准」一致。</p>
     *
     * @param resolvers 解析器列表
     * @param type 服务类型
     * @param classLoader 类加载器
     */
    public void setDynamicResolvers(List<ServiceResolver> resolvers, Class<?> type, ClassLoader classLoader) {
        List<ServiceResolver> dynamic = Wraps.list();
        for (ServiceResolver resolver : resolvers) {
            if (resolver.isDynamic()) {
                dynamic.add(resolver);
            }
        }
        this.dynamic = !dynamic.isEmpty();
        this.dynamicResolvers = dynamic;
        this.dynamicResolversSnapshot = resolvers;
        this.dynamicType = type;
        this.dynamicClassLoader = classLoader;
    }

    /**
     * 全量解析器快照（构造期登记的非动态解析器同样包含在内）。
     *
     * @return 解析器列表，未登记时返回 {@code null}
     */
    public List<ServiceResolver> dynamicResolversSnapshot() {
        return dynamicResolversSnapshot;
    }

    /**
     * 根据名称获取服务定义
     *
     * @param name 名称
     * @param args 构造参数
     * @return 服务定义
     */
    public ServiceDefinition getServiceDefinition(String name, Object... args) {
        String type = null;
        String name1 = name;
        name = name.toUpperCase();
        if (name.contains(SYMBOL_COLON)) {
            String[] split = name.split(SYMBOL_COLON, 2);
            type = split[0];
            name1 = split[1];
        }
        // 未命中缓存非空时才构建 key：热路径（正常注册完成后）通常不再变化，
        // 避免每次查询都拼接字符串。
        if (!dynamic && !missCache.isEmpty()) {
            String cacheKey = buildMissCacheKey(type, name1);
            if (missCache.contains(cacheKey)) {
                // 已确认不存在：直接返回，不再触发动态解析（每次解析都会扫 classpath）
                return DEFAULT_DEFINITION;
            }
        }

        // 快路径：definitions 的 key 就是服务名，直接取，不必为了大小写兼容全表扫描。
        // 这是 getExtension 的热路径（协议选实现/Server/Filter 枚举都走它）。
        SortedList<ServiceDefinition> direct = this.definitions.get(name1);
        if (null == direct) {
            direct = this.definitions.get(name);
        }
        if (null == direct) {
            direct = this.definitions.get(name1.toLowerCase());
        }
        if (null != direct) {
            // 直接取优先级最高的匹配项，不再为每次查询分配 SortedArrayList
            ServiceDefinition best = null;
            synchronized (direct) {
                for (ServiceDefinition serviceDefinition : direct) {
                    if ((null == type || type.equalsIgnoreCase(serviceDefinition.getDescribeType()))
                            && name1.equalsIgnoreCase(serviceDefinition.getName())) {
                        if (null == best || COMPARATOR.compare(serviceDefinition, best) < 0) {
                            best = serviceDefinition;
                        }
                    }
                }
            }
            if (null != best) {
                return preferDynamic(name1, type, best);
            }
        }

        // 兜底：历史行为，逐条扫描（兼容 describeType 变体与非常规 key）
        SortedList<ServiceDefinition> definitions = new SortedArrayList<>(COMPARATOR);
        for (Map.Entry<String, SortedList<ServiceDefinition>> entry : this.definitions.entrySet()) {
            SortedList<ServiceDefinition> entryValue = entry.getValue();
            synchronized (entryValue) {
                for (ServiceDefinition serviceDefinition : entryValue) {
                    if ((null == type || type.equalsIgnoreCase(serviceDefinition.getDescribeType()))
                            && name1.equalsIgnoreCase(serviceDefinition.getName())) {
                        definitions.add(serviceDefinition);
                    }
                }
            }
        }

        if (!definitions.isEmpty()) {
            return preferDynamic(name1, type, definitions.first());
        }

        SortedList<ServiceDefinition> definitions2 = new SortedArrayList<>(COMPARATOR);
        if (null != args) {
            for (String item : name.split(SYMBOL_COMMA)) {
                SortedList<ServiceDefinition> definitions1 = getDefinitions(item, args);
                if (null == definitions1) {
                    continue;
                }
                definitions2.addAll(definitions1);
                definitions2.addAll(createNameAware(name, definitions1, args));
            }
        }

        if (definitions2.isEmpty() && dynamic && null != dynamicResolvers) {
            for (ServiceResolver resolver : dynamicResolvers) {
                List<ServiceDefinition> resolved = resolveDynamic(resolver);
                for (ServiceDefinition sd : resolved) {
                    String sdName = sd.getName();
                    if (sdName == null) {
                        continue;
                    }
                    if ((null == type || type.equalsIgnoreCase(sd.getDescribeType()))
                            && name1.equalsIgnoreCase(sdName)) {
                        return sd;
                    }
                }
            }
        }

        if (definitions2.isEmpty()) {
            if (name1.startsWith(METHOD_GETTER)) {
                return getServiceDefinition(name1.substring(METHOD_GETTER.length()), args);
            }
            // 连动态解析也没找到：记下来，避免同名查询反复扫 classpath
            if (!dynamic) {
                missCache.add(buildMissCacheKey(type, name1));
            }
        }
        return definitions2.isEmpty() ? DEFAULT_DEFINITION : definitions2.first();
    }

    /**
     * 同名静态候选也必须与当前动态候选比较优先级，不能提前遮住热安装的服务。
     *
     * @param name 扩展名
     * @param describeType 可选描述类型
     * @param best 已找到的静态候选
     * @return 当前优先级最高的候选
     */
    private ServiceDefinition preferDynamic(String name, String describeType, ServiceDefinition best) {
        if (dynamic && dynamicResolvers != null) {
            for (ServiceResolver resolver : dynamicResolvers) {
                for (ServiceDefinition candidate : resolveDynamic(resolver)) {
                    if (name.equalsIgnoreCase(candidate.getName())
                            && (describeType == null || describeType.equalsIgnoreCase(candidate.getDescribeType()))
                            && COMPARATOR.compare(candidate, best) < 0) {
                        best = candidate;
                    }
                }
            }
        }
        return best;
    }

    /**
     * 构建未命中缓存的 key（格式与历史行为保持一致：type + ':' + 大写服务名）。
     *
     * @param type 描述类型，可为 {@code null}
     * @param name1 服务名（原始大小写）
     * @return 缓存 key
     */
    private static String buildMissCacheKey(String type, String name1) {
        return (null == type ? "" : type) + ':' + name1.toUpperCase();
    }

    /**
     * 清空未命中缓存（注册新定义后必须调用，否则之前查不到的名字会一直返回"不存在"）。
     */
    public void clearMissCache() {
        missCache.clear();
    }

    /**
     * 实时解析动态服务，不保留旧实例和旧类加载器。
     * <p>静态定义仍走 definitions 快路径；只有动态来源读取当前注册表。</p>
     *
     * @param resolver 动态解析器
     * @return 解析结果（不会为 null）
     */
    private List<ServiceDefinition> resolveDynamic(ServiceResolver resolver) {
        List<ServiceDefinition> resolved = resolver.resolve(dynamicType, dynamicClassLoader);
        return resolved == null ? Collections.emptyList() : resolved;
    }

    /**
     * 根据类型获取服务定义
     *
     * @param type 类型
     * @param args 构造参数
     * @return 服务定义
     */
    public ServiceDefinition getServiceDefinition(Class<?> type, Object[] args) {
        String name = type.getTypeName();
        for (SortedList<ServiceDefinition> value : definitions.values()) {
            for (ServiceDefinition serviceDefinition : value) {
                Object obj;
                try {
                    obj = serviceDefinition.newInstance(serviceAutowire, args);
                } catch (Exception e) {
                    if (log.isDebugEnabled()) {
                        log.debug("[SPI] 实例化 {} 失败：{}",
                            serviceDefinition.getImplClass() != null ? serviceDefinition.getImplClass()
                                    .getName() : "unknown",
                            e.getMessage());
                    }
                    continue;
                }
                if (null == obj) {
                    continue;
                }
                if (obj instanceof Class<?> clazz) {
                    if (clazz.isAssignableFrom(type)) {
                        return serviceDefinition;
                    }
                }

                String converted = Converter.convertIfNecessary(obj, String.class);
                if (StringUtils.equalsIgnoreCase(converted, name)) {
                    return serviceDefinition;
                }
            }
        }

        if (dynamic && null != dynamicResolvers) {
            for (ServiceResolver resolver : dynamicResolvers) {
                List<ServiceDefinition> resolved = resolveDynamic(resolver);
                for (ServiceDefinition sd : resolved) {
                    Class<?> implClass = sd.getImplClass();
                    if (null != implClass && type.isAssignableFrom(implClass)) {
                        return sd;
                    }
                }
            }
        }

        return null;
    }

    /**
     * 根据名称获取服务定义列表
     *
     * @param name 名称
     * @param args 构造参数
     * @return 服务定义列表
     */
    public SortedList<ServiceDefinition> getDefinitions(String name, Object... args) {
        boolean all = name == null;
        name = all ? DEFAULT : name.toUpperCase();
        SortedList<ServiceDefinition> rs = new SortedArrayList<>(COMPARATOR);

        SortedList<ServiceDefinition> serviceDefinitions = definitions.get(name);
        if (null != serviceDefinitions) {
            synchronized (serviceDefinitions) {
                rs.addAll(serviceDefinitions);
            }
        }

        for (Map.Entry<String, SortedList<ServiceDefinition>> entry : definitions.entrySet()) {
            if (name.equals(entry.getKey())) {
                continue;
            }

            SortedList<ServiceDefinition> entryValue = entry.getValue();
            if (all) {
                synchronized (entryValue) {
                    rs.addAll(entryValue);
                }
            } else if (null != args) {
                synchronized (entryValue) {
                    rs.addAll(createNameAware(name, entryValue, args));
                }
            }
        }

        if (dynamic && null != dynamicResolvers) {
            for (ServiceResolver resolver : dynamicResolvers) {
                List<ServiceDefinition> resolved = resolveDynamic(resolver);
                for (ServiceDefinition sd : resolved) {
                    String sdName = sd.getName();
                    if (sdName == null) {
                        continue;
                    }
                    if ((all || name.equalsIgnoreCase(sdName)) && !containsDefinition(rs, sd)) {
                        rs.add(sd);
                    }
                }
            }
        }

        return rs;
    }

    /**
     * 判断列表中是否已包含指定服务定义
     *
     * @param list 服务定义列表
     * @param target 目标服务定义
     * @return true 表示已包含
     */
    private boolean containsDefinition(SortedList<ServiceDefinition> list, ServiceDefinition target) {
        for (ServiceDefinition sd : list) {
            if (target.getObj() != null || sd.getObj() != null) {
                if (target.getObj() != null && target.getObj() == sd.getObj()) {
                    return true;
                }
                continue;
            }
            if (null != sd.getName() && sd.getName().equalsIgnoreCase(target.getName())) {
                return true;
            }
            if (null != sd.getImplClass() && null != target.getImplClass()
                    && sd.getImplClass().equals(target.getImplClass())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 创建 名称aware 匹配的服务定义集合
     *
     * @param name 名称
     * @param definitions 服务定义列表
     * @param args 构造参数
     * @return 匹配的服务定义集合
     */
    private <T> Collection<? extends ServiceDefinition> createNameAware(String name,
                                                                        SortedList<ServiceDefinition> definitions,
                                                                        Object[] args) {
        List<ServiceDefinition> rs = Wraps.list(definitions.size());
        for (ServiceDefinition definition : definitions) {
            if (!definition.isPresent()) {
                continue;
            }
            // 已缓存实例直接判名，避免为枚举而反复 construct + autowire 已单例化的实现
            Object cached = definition.getObj();
            if (cached != null) {
                if (cached instanceof NameAware && !containsName(((NameAware) cached).named(), name)) {
                    continue;
                }
                rs.add(definition);
                continue;
            }

            T obj = definition.newInstance(serviceAutowire, args);
            if (null == obj) {
                continue;
            }

            if (obj instanceof NameAware && !containsName(((NameAware) obj).named(), name)) {
                continue;
            }

            rs.add(definition);
        }
        return rs;
    }

    /**
     * 检查名称是否匹配
     *
     * @param named 名称数组
     * @param name 待匹配名称
     * @return true 表示匹配
     */
    private boolean containsName(String[] named, String name) {
        for (String s : named) {
            if (s.equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
    }
}
