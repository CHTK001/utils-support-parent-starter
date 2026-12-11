package com.chua.common.support.network.ipc.parser;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.network.ipc.annotations.IpcMethod;
import com.chua.common.support.network.server.filter.ServerFilter;
import com.chua.common.support.network.server.handler.ServerHandler;
import com.chua.common.support.network.server.filter.IpcServerFilter;
import com.chua.common.support.network.server.parser.ServerHandlerAnnotationParser;
import com.chua.common.support.objects.ObjectContext;
import com.chua.common.support.objects.definition.BeanDefinition;
import com.chua.common.support.objects.definition.MethodDefinition;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.utils.UrlUtils;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.chua.common.support.utils.StringUtils;

/**
 * 解析 {@link IpcMethod} 注解的 {@link ServerHandlerAnnotationParser} 实现。
 * <p>
 * 从 {@link ObjectContext} 中查找类或方法上标注了 {@link IpcMethod} 的 Bean，
 * 生成 IPC 路由处理器。类级注解作为公共前缀，方法级注解定义具体路径。
 * </p>
 *
 * @author CH
 * @since 2026/07/18
 */
@Spi("ipc-method")
public class IpcMethodServerHandlerParser implements ServerHandlerAnnotationParser {

    /**
     * 获取解析器的优先级。
     *
     * @return 优先级值
     */
    @Override
    public int getPriority() {
        return 0;
    }

    /**
     * 解析并生成 IPC 路由处理器列表。
     *
     * @param objectContext   对象上下文，包含所有 Bean 和方法定义信息
     * @param serverFilter    服务器过滤器，用于过滤特定类型的处理请求
     * @return 生成的 {@link ServerHandler} 列表
     */
    @Override
    public List<ServerHandler> parse(ObjectContext objectContext, ServerFilter serverFilter) {
        if (!(serverFilter instanceof IpcServerFilter)) {
            return List.of();
        }
        List<ServerHandler> result = Wraps.list();
        if (objectContext == null) {
            return result;
        }

        Set<String> processedClasses = Wraps.set();

        // 处理类级 @IpcMethod 注解的 Bean
        Map<String, Object> classBeans = objectContext.getBeansWithAnnotation(IpcMethod.class);
        if (classBeans != null) {
            for (Map.Entry<String, Object> entry : classBeans.entrySet()) {
                Object bean = entry.getValue();
                Class<?> clazz = bean.getClass();
                processedClasses.add(clazz.getName());
                String basePath = extractClassPath(clazz);
                for (Method method : clazz.getDeclaredMethods()) {
                    IpcMethod ann = method.getAnnotation(IpcMethod.class);
                    if (ann == null) {
                        continue;
                    }
                    String fullPath = joinPath(basePath, ann.value().trim());
                    ReflectUtils.setAccessibleAccessible(method);
                    result.add(new IpcMethodServerHandler(objectContext, clazz, method,
                            UrlUtils.normalizePath(fullPath)));
                }
            }
        }

        // 处理方法级 @IpcMethod 注解（类上无注解时）
        List<MethodDefinition> methodDefs = objectContext.getMethodWithAnnotation(IpcMethod.class);
        if (methodDefs != null) {
            for (MethodDefinition md : methodDefs) {
                IpcMethod ann = md.getMethod().getAnnotation(IpcMethod.class);
                if (ann == null) {
                    continue;
                }
                // MethodDefinition.getBean() 是「工厂方法返回值」，对普通方法恒为 null；
                // 声明该方法的实例在父定义上。取错 getter 会 NPE，且异常被上层 catch 吞掉，
                // 结果是所有 /ipc 路由整体消失（initialize 的 catch 只 warn，SLF4J NOP 时连 warn 都看不到）。
                BeanDefinition parent = md.getParentBeanDefinition();
                Object bean = parent == null ? null : parent.getBean();
                if (bean == null) {
                    continue;
                }
                Class<?> clazz = bean.getClass();
                // 只跳过「已由类级分支整体注册」的类；同一类上的多个方法必须全部注册，
                // 早期按类名去重会让一个类只保留第一个 @IpcMethod 方法
                if (processedClasses.contains(clazz.getName())) {
                    continue;
                }
                String path = UrlUtils.normalizePath(ann.value().trim());
                result.add(new IpcMethodServerHandler(objectContext, clazz, md.getMethod(), path));
            }
        }

        return result;
    }

    /**
     * 提取类上的路径前缀。
     *
     * @param clazz 需要提取路径的类
     * @return 类上的路径值，若无则返回空字符串
     */
    private static String extractClassPath(Class<?> clazz) {
        IpcMethod ann = clazz.getAnnotation(IpcMethod.class);
        if (ann != null) {
            return ann.value().trim();
        }
        return "";
    }

    /**
     * 拼接基础路径和方法路径。
     *
     * @param basePath      基础路径
     * @param methodName    方法路径
     * @return 拼接后的完整路径
     */
    private static String joinPath(String basePath, String methodName) {
        StringBuilder sb = new StringBuilder();
        if (StringUtils.isNotEmpty(basePath)) {
            if (!basePath.startsWith("/")) {
                sb.append("/");
            }
            sb.append(basePath);
        }
        if (StringUtils.isNotEmpty(methodName)) {
            if (!methodName.startsWith("/") && !sb.isEmpty() && !sb.toString().endsWith("/")) {
                sb.append("/");
            }
            sb.append(methodName);
        }
        String result = sb.toString();
        if (result.isEmpty()) {
            return "/";
        }
        return result;
    }

}
