package com.chua.asm.support.script;

import com.chua.common.support.lang.script.marker.BeanDefinition;
import com.chua.common.support.reflection.ReflectUtils;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 动态类构建器：链式拼装字段、构造器、getter / setter、带参数方法、实现与继承，
 * 最终编译成对象。
 *
 * <p>所有成员都由字符串或 {@link Class} 描述，{@link #source()} 产出的就是一段
 * 可直接编译的完整类源码；本类只实现门户 {@link BeanDefinition}，
 * 调用方经 {@code ServiceProvider} 取 {@code ScriptMarker}（动态标记器）后
 * {@code create(...)} 取本实现，不直接依赖实现类。入口示例：</p>
 *
 * <pre>{@code
 * BeanDefinition bean = marker.create("demo.Account")
 *         .importType("java.util.*")
 *         .implementsType(java.io.Serializable.class)
 *         .field("name").string().withDefaultValue("\"anonymous\"").withGetter().withSetter().done()
 *         .field("visits").intType().withGetter().done()
 *         .field("active").booleanType().withValue(true).isPublic().done()
 *         .constructor().withParam(String.class, "name").withBody("this.name = name;").done()
 *         .method("describe")
 *             .withReturn(String.class)
 *             .withParam(String.class, "prefix")
 *             .withBody("return prefix + name;")
 *             .isPublic()
 *             .done()
 *         .done();
 * Object instance = bean.build("zhuge");
 * }</pre>
 *
 * <p>链式入口：</p>
 * <ul>
 *   <li>字段 — {@link #field(String)} / {@link #stringField(String)} /
 *   {@link #intField(String)} / {@link #booleanField(String)} ... 返回字段构建器，
 *   可 {@code withType(Class|String)} / {@code string()} / {@code intType()} /
 *   {@code withDefaultValue} / {@code withValue} /
 *   {@code isPublic} / {@code isStatic} / {@code withGetter} / {@code withSetter}，
 *   {@code done()} 回到类构建器；</li>
 *   <li>构造器 — {@link #constructor()} 返回构造器构建器，
 *   可 {@code withParam} / {@code withBody} / {@code isPublic}；</li>
 *   <li>方法 — {@link #method(String, String...)} 返回方法构建器，
 *   可 {@code withReturn(Class|String)} / {@code isVoid} /
 *   {@code withParam} / {@code withBody} / {@code withOverrider} / {@code isPublic} /
 *   {@code isStatic} / {@code withThrows}，{@code done()} 回到类构建器；</li>
 *   <li>访问器 — {@link #getter(String)} / {@link #setter(String)} /
 *   {@link #getterAndSetter(String)} / {@link #accessors()}；</li>
 *   <li>实现与继承 — {@link #extendsType(Class)} / {@link #implementsType(Class<?>...)}；</li>
 *   <li>import — {@link #importType(String...)} / {@link #importType(Class<?>...)},
 *   支持 {@code java.util.*} 通配与任意长度。</li>
 * </ul>
 *
 * <p>构建器本身不编译，最后一次 {@link #build(Object...)} / {@link #toClass()} 才交给
 * {@link DynamicScriptMarker}，因此同一构建器可以反复构建（每次都会重新编译）。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
public final class ScriptBeanBuilder implements BeanDefinition {

    /**
     * 字段修饰符（用于从完整声明里剥出类型）
     */
    private static final Set<String> MODIFIERS = Set.of(
            "public", "private", "protected", "static", "final", "volatile", "transient");

    /**
     * 所属标记器
     */
    private final DynamicScriptMarker marker;

    /**
     * 包名，无包时为空串
     */
    private final String packageName;

    /**
     * 简单类名
     */
    private final String simpleName;

    /**
     * 字段，按声明顺序
     */
    private final List<FieldModel> fields = new ArrayList<>();

    /**
     * 构造器
     */
    private final List<ConstructorModel> constructors = new ArrayList<>();

    /**
     * 已成型方法（含注解行），按链式调用顺序保存
     */
    private final List<String> methods = new ArrayList<>();

    /**
     * 需要生成 getter 的字段
     */
    private final Set<String> getterFields = new LinkedHashSet<>();

    /**
     * 需要生成 setter 的字段
     */
    private final Set<String> setterFields = new LinkedHashSet<>();

    /**
     * 父类型，允许为 null
     */
    private String extendType;

    /**
     * 接口列表
     */
    private final List<String> interfaceTypes = new ArrayList<>();

    /**
     * import 列表
     */
    private final List<String> imports = new ArrayList<>();

    /**
     * 父类加载器，null 表示回落标记器默认
     */
    private ClassLoader parentClassLoader;

    /**
     * 接口映射：语义接口 → 动态实现类
     */
    private final Map<Class<?>, Class<?>> interfaceMappings = new LinkedHashMap<>();

    /**
     * 兜底值，null 表示关闭
     */
    private Object fallback;

    /**
     * 创建构建器。
     *
     * @param marker    所属标记器
     * @param className 全限定类名，允许省略包名
     */
    ScriptBeanBuilder(DynamicScriptMarker marker, String className) {
        if (className == null || className.trim().isEmpty()) {
            throw new IllegalArgumentException("类名不能为空");
        }
        String trimmed = className.trim();
        int dot = trimmed.lastIndexOf('.');
        this.packageName = dot < 0 ? "" : trimmed.substring(0, dot);
        this.simpleName = dot < 0 ? trimmed : trimmed.substring(dot + 1);
        if (simpleName.isEmpty() || !Character.isJavaIdentifierStart(simpleName.charAt(0))) {
            throw new IllegalArgumentException("非法类名: " + className);
        }
        for (int i = 1; i < simpleName.length(); i++) {
            if (!Character.isJavaIdentifierPart(simpleName.charAt(i))) {
                throw new IllegalArgumentException("非法类名: " + className);
            }
        }
        this.marker = marker;
    }

    /**
     * 声明字段：返回字段链式构建器（类型待定，需 {@code withType}，快捷见 {@code string()}）。
     *
     * @param name 字段名
     * @return 字段构建器
     */
    @Override
    public FieldBuilder field(String name) {
        return new FieldBuilder(this, addField(name));
    }

    /**
     * {@code String} 类型快捷（类级入口，与 {@code .field("name").string()} 等价）。
     *
     * @param name 字段名
     * @return 字段构建器
     */
    @Override
    public FieldBuilder stringField(String name) {
        FieldBuilder builder = new FieldBuilder(this, addField(name));
        builder.withType("String");
        return builder;
    }

    @Override
    public FieldBuilder intField(String name) {
        FieldBuilder builder = new FieldBuilder(this, addField(name));
        builder.withType("int");
        return builder;
    }

    @Override
    public FieldBuilder longField(String name) {
        FieldBuilder builder = new FieldBuilder(this, addField(name));
        builder.withType("long");
        return builder;
    }

    @Override
    public FieldBuilder doubleField(String name) {
        FieldBuilder builder = new FieldBuilder(this, addField(name));
        builder.withType("double");
        return builder;
    }

    @Override
    public FieldBuilder booleanField(String name) {
        FieldBuilder builder = new FieldBuilder(this, addField(name));
        builder.withType("boolean");
        return builder;
    }

    /**
     * 按完整声明添加字段，如 {@code private List<String> tags = new ArrayList<>();}。
     *
     * @param declaration 字段声明（结尾分号可省略）
     * @return 当前构建器
     */
    @Override
    public BeanDefinition fieldDeclaration(String declaration) {
        fields.add(FieldModel.parse(declaration));
        return this;
    }

    /**
     * 生成字段的 getter（{@code boolean} 字段生成 {@code isXxx}）。
     *
     * @param fieldName 已声明字段名
     * @return 当前构建器
     */
    @Override
    public BeanDefinition getter(String fieldName) {
        getterFields.add(requireField(fieldName).name);
        return this;
    }

    @Override
    public BeanDefinition setter(String fieldName) {
        setterFields.add(requireField(fieldName).name);
        return this;
    }

    @Override
    public BeanDefinition getterAndSetter(String fieldName) {
        return getter(fieldName).setter(fieldName);
    }

    /**
     * 生成全部字段的 getter 与 setter。
     *
     * @return 当前构建器
     */
    @Override
    public BeanDefinition accessors() {
        for (FieldModel model : List.copyOf(fields)) {
            getterFields.add(model.name);
            setterFields.add(model.name);
        }
        return this;
    }

    /**
     * 开启构造器链式构建：{@code withParam / withBody / isPublic / done}。
     *
     * @return 构造器构建器
     */
    @Override
    public BeanConstructorBuilder constructor() {
        ConstructorModel model = new ConstructorModel();
        constructors.add(model);
        return new ConstructorBuilder(this, model);
    }

    /**
     * 声明无参构造器（快捷方式）：{@code noArgConstructor().withBody(...)...done()}，
     * 不写方法体时就是空构造器。
     *
     * @return 构造器构建器
     */
    @Override
    public BeanConstructorBuilder noArgConstructor() {
        return constructor();
    }

    /**
     * 声明带指定参数的构造器（快捷方式）：每个参数形如 {@code "String name"}。
     *
     * @param parameters 形参声明源码，如 {@code "String name"}, {@code "int age"}
     * @return 构造器构建器
     */
    @Override
    public BeanConstructorBuilder constructorWithParams(String... parameters) {
        ConstructorBuilder builder = (ConstructorBuilder) constructor();
        builder.withParams(parameters);
        return builder;
    }

    /**
     * 开启链式方法构建：{@code withReturn / withParam / withBody / withOverrider / isPublic ...}。
     *
     * @param name   方法名
     * @param params 形参列表源码，可省略
     * @return 方法构建器
     */
    @Override
    public BeanMethodBuilder method(String name, String... params) {
        MethodBuilder builder = new MethodBuilder(this, requireName(name));
        for (String param : params) {
            builder.withParam(param);
        }
        return builder;
    }

    @Override
    public BeanDefinition importType(String... types) {
        if (types != null) {
            for (String type : types) {
                String value = requireType(type);
                if (!imports.contains(value)) {
                    imports.add(value);
                }
            }
        }
        return this;
    }

    @Override
    public BeanDefinition importType(Class<?>... types) {
        if (types != null) {
            for (Class<?> type : types) {
                importType(canonical(type));
            }
        }
        return this;
    }

    @Override
    public BeanDefinition extendsType(String type) {
        this.extendType = requireType(type);
        return this;
    }

    @Override
    public BeanDefinition extendsType(Class<?> type) {
        return extendsType(canonical(type));
    }

    @Override
    public BeanDefinition implementsType(String type) {
        this.interfaceTypes.add(requireType(type));
        return this;
    }

    @Override
    public BeanDefinition implementsType(Class<?> type) {
        return implementsType(canonical(type));
    }

    @Override
    public BeanDefinition implementsType(String... types) {
        if (types != null) {
            for (String type : types) {
                implementsType(type);
            }
        }
        return this;
    }

    @Override
    public BeanDefinition implementsType(Class<?>... types) {
        return importType(types).implementsType(canonical(types));
    }

    @Override
    public BeanDefinition withClassLoader(ClassLoader loader) {
        this.parentClassLoader = loader;
        return this;
    }

    /**
     * 当前生效的父类加载器（显式设置优先，否则标记器默认）。
     *
     * @return 父类加载器，允许为 null
     */
    public ClassLoader parentClassLoader() {
        return parentClassLoader;
    }

    @Override
    public BeanDefinition withMapping(Class<?> semanticInterface, Class<?> dynamicImpl) {
        if (semanticInterface == null || dynamicImpl == null) {
            throw new IllegalArgumentException("接口映射不能为空");
        }
        interfaceMappings.put(semanticInterface, dynamicImpl);
        return this;
    }

    @Override
    public BeanDefinition withFallback(Object value) {
        this.fallback = value;
        return this;
    }

    /**
     * 生成完整类源码。
     *
     * @return 可直接编译的类源码
     */
    public String source() {
        validate();
        StringBuilder source = new StringBuilder();
        if (!packageName.isEmpty()) {
            source.append("package ").append(packageName).append(";\n");
        }
        for (String importType : imports) {
            source.append("import ").append(importType).append(";\n");
        }
        source.append("public class ").append(simpleName);
        if (extendType != null) {
            source.append(" extends ").append(extendType);
        }
        if (!interfaceTypes.isEmpty()) {
            source.append(" implements ").append(String.join(", ", interfaceTypes));
        }
        source.append(" {\n");
        for (FieldModel model : fields) {
            source.append(model.render());
        }
        if (constructors.isEmpty()) {
            source.append("    public ").append(simpleName).append("() {\n    }\n");
        } else {
            for (ConstructorModel model : constructors) {
                source.append(model.render(simpleName));
            }
        }
        for (FieldModel model : fields) {
            if (getterFields.contains(model.name)) {
                source.append(getterSource(model));
            }
            if (setterFields.contains(model.name)) {
                source.append(setterSource(model));
            }
        }
        for (String method : methods) {
            source.append(method).append("\n");
        }
        source.append("}\n");
        return source.toString();
    }

    /**
     * 编译并实例化（无构造参数）；失败时回落 {@link #withFallback(Object)} 兜底值。
     *
     * @return 对象实例
     */
    @Override
    public Object build() {
        return build(new Object[0]);
    }

    /**
     * 编译并按构造参数实例化；失败时回落兜底值。
     *
     * @param args 构造器参数
     * @return 对象实例
     */
    @Override
    public Object build(Object... args) {
        Object[] params = args == null ? new Object[0] : args;
        try {
            Class<?> type = compileOrNull();
            if (type == null) {
                return fallback;
            }
            return instantiate(type, params);
        } catch (Throwable failure) {
            if (fallback != null) {
                return fallback;
            }
            if (failure instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (failure instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("动态类构造失败: " + packageName + "." + simpleName, failure);
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T buildAs(Class<T> semanticInterface) {
        if (semanticInterface == null) {
            throw new IllegalArgumentException("语义接口不能为空");
        }
        Class<?> mapped = interfaceMappings.get(semanticInterface);
        Object target;
        try {
            Class<?> type = compileOrNull();
            if (type == null) {
                throw new IllegalStateException("动态类编译失败");
            }
            Object instance = ReflectUtils.newInstance(findConstructor(type), new Object[0]);
            // 桥接模式：代理在语义接口侧，内部反射调动态实现，不直接转型
            target = mapped != null && mapped != type
                    ? instantiate(mapped, new Object[0])
                    : instance;
            if (semanticInterface.isInstance(target)) {
                return (T) target;
            }
            return bridge(semanticInterface, target);
        } catch (RuntimeException failure) {
            if (fallback != null && semanticInterface.isInstance(fallback)) {
                return (T) fallback;
            }
            throw failure;
        } catch (Exception failure) {
            if (fallback != null && semanticInterface.isInstance(fallback)) {
                return (T) fallback;
            }
            throw new IllegalStateException("动态类代理构建失败: " + semanticInterface.getName(), failure);
        }
    }

    /**
     * 只编译成 Class（不实例化）。
     *
     * @return 编译类，编译失败返回 null（兜底为接口侧语义，见 buildAs）
     */
    @Override
    public Class<?> toClass() {
        try {
            return compileOrNull();
        } catch (RuntimeException | Error failure) {
            return null;
        }
    }

    /**
     * 完成（收尾，保持链式可继续）。
     *
     * @return 当前构建器
     */
    @Override
    public BeanDefinition done() {
        return this;
    }

    /**
     * 编译源码（走父类加载器通道）。
     *
     * @return 编译类，失败返回 null
     */
    private Class<?> compileOrNull() {
        try {
            return marker.compile(source(), parentClassLoader);
        } catch (RuntimeException | Error failure) {
            // 编译失败不是 null 结果：兜底语义由 build/buildAs 消费本方法时抛出，
            // 这里保留原始异常给上层（build/buildAs 已按 withFallback 决策）
            throw failure;
        }
    }

    /**
     * 找无参构造器并准备调用。
     *
     * @param type 动态类
     * @return 构造器
     * @throws Exception 构造失败
     */
    private static java.lang.reflect.Constructor<?> findConstructor(Class<?> type) throws Exception {
        java.lang.reflect.Constructor<?> constructor = com.chua.common.support.reflection.ReflectUtils.getDeclaredConstructorChecked(type);
        com.chua.common.support.reflection.ReflectUtils.setAccessibleAccessible(constructor);
        return constructor;
    }

    /**
     * 实例化（按参匹配构造器，兼容基本类型装箱）。
     *
     * @param type 动态类
     * @param args 构造器参数
     * @return 对象实例
     * @throws Exception 构造失败
     */
    private static Object instantiate(Class<?> type, Object... args) throws Exception {
        for (java.lang.reflect.Constructor<?> candidate : type.getDeclaredConstructors()) {
            if (candidate.getParameterCount() != args.length) {
                continue;
            }
            if (!isCompatible(candidate.getParameterTypes(), args)) {
                continue;
            }
            com.chua.common.support.reflection.ReflectUtils.setAccessibleAccessible(candidate);
            return ReflectUtils.newInstance(candidate, args);
        }
        throw new NoSuchMethodException("未找到匹配构造器: " + type.getName()
                + "/" + Arrays.toString(args));
    }

    /**
     * 构造器参数是否兼容（基本类型 ↔ 包装类、null、继承；参数为类型数组时按类兼容判断）。
     *
     * @param types 构造器参数类型
     * @param args  实际参数
     * @return 兼容返回 true
     */
    private static boolean isCompatible(Class<?>[] types, Object[] args) {
        if (types.length != args.length) {
            return false;
        }
        for (int i = 0; i < types.length; i++) {
            Object value = args[i];
            if (value == null) {
                if (types[i].isPrimitive()) {
                    return false;
                }
                continue;
            }
            if (value instanceof Class<?> actual) {
                if (!wrap(types[i]).isAssignableFrom(actual)) {
                    return false;
                }
                continue;
            }
            if (!wrap(types[i]).isAssignableFrom(value.getClass())) {
                return false;
            }
        }
        return true;
    }

    /**
     * 基本类型转包装类。
     *
     * @param type 类型
     * @return 包装类
     */
    private static Class<?> wrap(Class<?> type) {
        if (!type.isPrimitive()) {
            return type;
        }
        if (type == boolean.class) {
            return Boolean.class;
        }
        if (type == byte.class) {
            return Byte.class;
        }
        if (type == short.class) {
            return Short.class;
        }
        if (type == int.class) {
            return Integer.class;
        }
        if (type == long.class) {
            return Long.class;
        }
        if (type == float.class) {
            return Float.class;
        }
        if (type == double.class) {
            return Double.class;
        }
        if (type == char.class) {
            return Character.class;
        }
        return Void.class;
    }

    /**
     * 桥接代理：语义接口方法经内部反射调动态实现的同名方法。
     *
     * <p>跨类加载器时语义接口的 {@link Class} 与动态实现侧不是同一个，
     * 直接转型会 {@code ClassCastException}；代理只在语义侧存在，
     * 调用时按方法名 + 参数类型找动态实现的方法并反射执行，
     * 找不到方法或实现抛异常时按 {@link #withFallback(Object)} 兜底（兜底须满足语义接口）。</p>
     *
     * @param semanticInterface 语义接口
     * @param target            动态实现实例
     * @return 语义接口代理
     */
    @SuppressWarnings("unchecked")
    private <T> T bridge(Class<T> semanticInterface, Object target) {
        InvocationHandler handler = (proxy, method, args) -> {
            Object[] callArgs = args == null ? new Object[0] : args;
            try {
                Method impl = findMethod(target.getClass(), method);
                if (impl == null) {
                    return fallbackValue(semanticInterface);
                }
                com.chua.common.support.reflection.ReflectUtils.setAccessibleAccessible(impl);
                return impl.invoke(target, callArgs);
            } catch (InvocationTargetException failure) {
                Throwable cause = failure.getCause() == null ? failure : failure.getCause();
                if (fallback != null && semanticInterface.isInstance(fallback)) {
                    return fallback;
                }
                if (cause instanceof RuntimeException runtime) {
                    throw runtime;
                }
                if (cause instanceof Error error) {
                    throw error;
                }
                throw new IllegalStateException("动态实现调用失败: " + method.getName(), cause);
            } catch (RuntimeException | Error failure) {
                if (fallback != null && semanticInterface.isInstance(fallback)) {
                    return fallback;
                }
                throw failure;
            }
        };
        return ReflectUtils.newProxy(semanticInterface.getClassLoader(),
                new Class<?>[]{semanticInterface}, handler);
    }

    /**
     * 兜底值（须满足语义接口）。
     *
     * @param semanticInterface 语义接口
     * @return 兜底值或 null
     */
    private Object fallbackValue(Class<?> semanticInterface) {
        return fallback != null && semanticInterface.isInstance(fallback) ? fallback : null;
    }

    /**
     * 按方法签名在动态实现上找方法（名称 + 参数类型兼容）。
     *
     * @param type   动态实现类型
     * @param method 语义接口方法
     * @return 同名方法，找不到返回 null
     */
    private static Method findMethod(Class<?> type, Method method) {
        try {
            Method impl = com.chua.common.support.reflection.ReflectUtils.getMethod(type, method.getName(), method.getParameterTypes());
            com.chua.common.support.reflection.ReflectUtils.setAccessibleAccessible(impl);
            return impl;
        } catch (NoSuchMethodException ignored) {
            // 继续按名称 + 参数数兼容查找
        }
        for (Method impl : type.getMethods()) {
            if (!impl.getName().equals(method.getName())
                    || impl.getParameterCount() != method.getParameterCount()) {
                continue;
            }
            if (isCompatible(impl.getParameterTypes(), method.getParameterTypes())) {
                com.chua.common.support.reflection.ReflectUtils.setAccessibleAccessible(impl);
                return impl;
            }
        }
        return null;
    }

    /**
     * 追加已成型的方法（供方法构建器 done 使用）。
     * 追加已成型的方法（供 {@link MethodBuilder#done()} 使用）。
     *
     * @param member 方法源码
     */
    void addMember(String member) {
        methods.add(member);
    }

    /**
     * 追加构造器（供 {@link ConstructorBuilder#done()} 使用）。
     *
     * @param model 构造器模型
     */
    void addConstructor(ConstructorModel model) {
        constructors.add(model);
    }

    /**
     * 声明字段并返回模型（供字段构建器使用）。
     *
     * @param name 字段名
     * @return 字段模型
     */
    private FieldModel addField(String name) {
        FieldModel model = new FieldModel(requireName(name));
        fields.add(model);
        return model;
    }

    /**
     * 按字段名查找字段。
     *
     * @param fieldName 字段名
     * @return 字段模型
     */
    private FieldModel requireField(String fieldName) {
        String name = requireName(fieldName);
        for (FieldModel model : fields) {
            if (model.name.equals(name)) {
                return model;
            }
        }
        throw new IllegalStateException("未声明字段: " + name + "，请先调用 field(...)");
    }

    /**
     * 编译前校验：字段类型与抽象方法体必须自洽。
     */
    private void validate() {
        for (FieldModel model : fields) {
            if (model.rawDeclaration == null && model.type == null) {
                throw new IllegalStateException("字段 " + model.name + " 缺少类型，请先调用 withType(...)");
            }
        }
    }

    /**
     * 生成 getter 源码。
     *
     * @param model 字段模型
     * @return getter 源码
     */
    private static String getterSource(FieldModel model) {
        String prefix = "boolean".equals(model.type) ? "is" : "get";
        return "    public " + model.type + " " + prefix + capitalize(model.name)
                + "() {\n        return " + model.name + ";\n    }\n";
    }

    /**
     * 生成 setter 源码。
     *
     * @param model 字段模型
     * @return setter 源码
     */
    private static String setterSource(FieldModel model) {
        return "    public void set" + capitalize(model.name) + "(" + model.type + " " + model.name
                + ") {\n        this." + model.name + " = " + model.name + ";\n    }\n";
    }

    /**
     * 校验非空类型。
     *
     * @param type 类型
     * @return 类型
     */
    private static String requireType(String type) {
        if (type == null || type.trim().isEmpty()) {
            throw new IllegalArgumentException("类型不能为空");
        }
        return type.trim();
    }

    /**
     * 校验非空名字。
     *
     * @param name 名字
     * @return 名字
     */
    private static String requireName(String name) {
        if (name == null || name.trim().isEmpty()) {
            throw new IllegalArgumentException("名字不能为空");
        }
        return name.trim();
    }

    /**
     * 取 {@link Class} 的源码类型名。
     *
     * @param type 类型
     * @return 类型名
     */
    static String canonical(Class<?> type) {
        if (type == null) {
            throw new IllegalArgumentException("类型不能为空");
        }
        String name = type.getCanonicalName();
        if (name == null) {
            name = type.getName().replace('$', '.');
        }
        return name;
    }

    /**
     * 批量把 {@link Class} 转成源码类型名。
     *
     * @param types 类型
     * @return 类型名数组
     */
    private static String[] canonical(Class<?>[] types) {
        if (types == null || types.length == 0) {
            return new String[0];
        }
        String[] names = new String[types.length];
        for (int i = 0; i < types.length; i++) {
            names[i] = canonical(types[i]);
        }
        return names;
    }

    /**
     * 方法体补花括号。
     *
     * @param body 方法体
     * @return 带花括号且含分号的语句块
     */
    static String wrapBody(String body) {
        String text = body == null ? "" : body.trim();
        if (text.startsWith("{")) {
            return text;
        }
        if (!text.isEmpty() && !text.endsWith(";") && !text.endsWith("}")) {
            text = text + ";";
        }
        return "{" + text + "}";
    }

    /**
     * 取花括号内部的语句。
     *
     * @param body 已补花括号的方法体
     * @return 内部语句
     */
    static String innerBody(String body) {
        String text = body == null ? "" : body.trim();
        if (text.startsWith("{") && text.endsWith("}")) {
            return text.substring(1, text.length() - 1).trim();
        }
        return text;
    }

    /**
     * 渲染方法体：单句压一行，多句/多行展开成块。
     *
     * @param body   已补花括号的方法体
     * @param indent 语句缩进
     * @return 源码
     */
    private static String renderBody(String body, String indent) {
        String inner = innerBody(body);
        if (inner.isEmpty()) {
            return "{\n" + indent + "}";
        }
        if (!inner.contains("\n") && inner.indexOf(';') == inner.lastIndexOf(';')) {
            return "{" + inner + "}";
        }
        StringBuilder rendered = new StringBuilder("{\n");
        for (String line : inner.split("\n")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                rendered.append(indent).append(trimmed).append('\n');
            }
        }
        rendered.append(indent, 0, indent.length() - 4).append('}');
        return rendered.toString();
    }

    /**
     * 修饰符补词（保持顺序、不重复）。
     *
     * @param modifiers 现有修饰符
     * @param token     新修饰符
     * @return 修饰符串
     */
    private static String withToken(String modifiers, String token) {
        if (modifiers.isEmpty()) {
            return token;
        }
        if ((" " + modifiers + " ").contains(" " + token + " ")) {
            return modifiers;
        }
        return modifiers + " " + token;
    }

    /**
     * 字段名首字母大写。
     *
     * @param name 字段名
     * @return 首字母大写
     */
    private static String capitalize(String name) {
        if (name.isEmpty()) {
            return name;
        }
        return Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    /**
     * 把 Java 字面量渲染成源码。
     *
     * @param value 字面量
     * @return 源码
     */
    private static String literal(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof String text) {
            return "\"" + escape(text, '"') + "\"";
        }
        if (value instanceof Character text) {
            return "'" + escape(String.valueOf(text), '\'') + "'";
        }
        if (value instanceof Long number) {
            return number + "L";
        }
        if (value instanceof Float number) {
            return number + "f";
        }
        if (value instanceof Number || value instanceof Boolean) {
            return value.toString();
        }
        if (value instanceof Enum<?> constant) {
            return canonical(constant.getDeclaringClass()) + "." + constant.name();
        }
        throw new IllegalArgumentException("无法把 " + value.getClass().getName()
                + " 渲染成字面量，代码表达式请用 withDefaultValue(String)");
    }

    /**
     * 转义字面量。
     *
     * @param text   原文
     * @param quote  引号字符
     * @return 转义文本
     */
    private static String escape(String text, char quote) {
        StringBuilder escaped = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == quote || c == '\\') {
                escaped.append('\\').append(c);
            } else if (c == '\n') {
                escaped.append("\\n");
            } else if (c == '\r') {
                escaped.append("\\r");
            } else if (c == '\t') {
                escaped.append("\\t");
            } else {
                escaped.append(c);
            }
        }
        return escaped.toString();
    }

    /**
     * 字段模型：类型 / 修饰符 / 默认值都可后续修改。
     */
    static final class FieldModel {

        /**
         * 字段名
         */
        private final String name;

        /**
         * 类型
         */
        private String type;

        /**
         * 完整声明；非空时按原样渲染
         */
        private String rawDeclaration;

        /**
         * 默认值（代码表达式）
         */
        private String defaultValue;

        /**
         * 修饰符
         */
        private String modifiers = "private";

        /**
         * 创建字段模型。
         *
         * @param name 字段名
         */
        private FieldModel(String name) {
            this.name = name;
        }

        /**
         * 解析完整声明。
         *
         * @param declaration 字段声明
         * @return 字段模型
         */
        static FieldModel parse(String declaration) {
            String text = declaration == null ? "" : declaration.trim();
            if (text.isEmpty()) {
                throw new IllegalArgumentException("字段声明不能为空");
            }
            if (!text.endsWith(";")) {
                text = text + ";";
            }
            String withoutSemicolon = text.substring(0, text.length() - 1).trim();
            int initializer = indexOfInitializer(withoutSemicolon);
            String left = initializer < 0 ? withoutSemicolon : withoutSemicolon.substring(0, initializer).trim();
            String[] tokens = left.split("\\s+");
            if (tokens.length < 2) {
                throw new IllegalArgumentException("字段声明至少需要类型与名字: " + declaration);
            }
            int firstTypeToken = 0;
            while (firstTypeToken < tokens.length - 1 && MODIFIERS.contains(tokens[firstTypeToken])) {
                firstTypeToken++;
            }
            StringBuilder type = new StringBuilder();
            for (int i = firstTypeToken; i < tokens.length - 1; i++) {
                if (type.length() > 0) {
                    type.append(' ');
                }
                type.append(tokens[i]);
            }
            if (type.length() == 0) {
                throw new IllegalArgumentException("字段声明缺少类型: " + declaration);
            }
            FieldModel model = new FieldModel(tokens[tokens.length - 1]);
            model.type = type.toString();
            model.rawDeclaration = text.trim();
            return model;
        }

        /**
         * 定位赋值号（跳过泛型里的尖括号内容）。
         *
         * @param text 声明
         * @return 赋值号下标，无初始化时 -1
         */
        private static int indexOfInitializer(String text) {
            int depth = 0;
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (c == '<') {
                    depth++;
                } else if (c == '>') {
                    depth--;
                } else if (c == '=' && depth == 0) {
                    return i;
                }
            }
            return -1;
        }

        /**
         * 渲染字段。
         *
         * @return 源码
         */
        String render() {
            if (rawDeclaration != null) {
                return "    " + rawDeclaration + "\n";
            }
            StringBuilder rendered = new StringBuilder("    ");
            if (!modifiers.isEmpty()) {
                rendered.append(modifiers).append(' ');
            }
            rendered.append(type).append(' ').append(name);
            if (defaultValue != null) {
                rendered.append(" = ").append(defaultValue);
            }
            rendered.append(";\n");
            return rendered.toString();
        }
    }

    /**
     * 构造器模型。
     */
    static final class ConstructorModel {

        /**
         * 修饰符
         */
        private String modifiers = "public";

        /**
         * 形参列表
         */
        private final List<String> parameters = new ArrayList<>();

        /**
         * 方法体（已补花括号）
         */
        private String body = "{\n    }";

        /**
         * 抛出异常
         */
        private final List<String> throwsTypes = new ArrayList<>();

        /**
         * 注解
         */
        private final List<String> annotations = new ArrayList<>();

        /**
         * 渲染构造器。
         *
         * @param simpleName 类名
         * @return 源码
         */
        String render(String simpleName) {
            StringBuilder rendered = new StringBuilder();
            for (String annotation : annotations) {
                rendered.append("    @").append(annotation).append('\n');
            }
            rendered.append("    ").append(modifiers).append(' ').append(simpleName)
                    .append('(').append(String.join(", ", parameters)).append(')');
            if (!throwsTypes.isEmpty()) {
                rendered.append(" throws ").append(String.join(", ", throwsTypes));
            }
            rendered.append(' ').append(renderBody(body, "        ")).append('\n');
            return rendered.toString();
        }
    }

    /**
     * 字段子构建器：{@code withType / withDefaultValue / isPublic / withGetter ...}，{@link #done()} 回类构建器。
     */
    public static final class FieldBuilder implements BeanDefinition.BeanFieldBuilder {

        /**
         * 所属类构建器
         */
        private final ScriptBeanBuilder owner;

        /**
         * 字段模型
         */
        private final FieldModel model;

        /**
         * 创建字段构建器。
         *
         * @param owner 所属类构建器
         * @param model 字段模型
         */
        FieldBuilder(ScriptBeanBuilder owner, FieldModel model) {
            this.owner = owner;
            this.model = model;
        }

        @Override
        public BeanDefinition.BeanFieldBuilder withType(String type) {
            model.type = requireType(type);
            return this;
        }

        @Override
        public BeanDefinition.BeanFieldBuilder withType(Class<?> type) {
            return withType(canonical(type));
        }

        @Override
        public BeanDefinition.BeanFieldBuilder string() {
            return withType("String");
        }

        @Override
        public BeanDefinition.BeanFieldBuilder intType() {
            return withType("int");
        }

        @Override
        public BeanDefinition.BeanFieldBuilder longType() {
            return withType("long");
        }

        @Override
        public BeanDefinition.BeanFieldBuilder doubleType() {
            return withType("double");
        }

        @Override
        public BeanDefinition.BeanFieldBuilder booleanType() {
            return withType("boolean");
        }

        @Override
        public BeanDefinition.BeanFieldBuilder withDefaultValue(String expression) {
            model.defaultValue = expression == null ? null : expression.trim();
            return this;
        }

        @Override
        public BeanDefinition.BeanFieldBuilder withValue(Object value) {
            model.defaultValue = literal(value);
            return this;
        }

        @Override
        public BeanDefinition.BeanFieldBuilder withModifier(String modifiers) {
            if (modifiers != null && !modifiers.trim().isEmpty()) {
                model.modifiers = modifiers.trim();
            }
            return this;
        }

        @Override
        public BeanDefinition.BeanFieldBuilder isPublic() {
            return withModifier("public");
        }

        @Override
        public BeanDefinition.BeanFieldBuilder isPrivate() {
            return withModifier("private");
        }

        @Override
        public BeanDefinition.BeanFieldBuilder isPackagePrivate() {
            return withModifier("");
        }

        @Override
        public BeanDefinition.BeanFieldBuilder isProtected() {
            return withModifier("protected");
        }

        @Override
        public BeanDefinition.BeanFieldBuilder isStatic() {
            model.modifiers = withToken(model.modifiers, "static");
            return this;
        }

        @Override
        public BeanDefinition.BeanFieldBuilder isFinal() {
            model.modifiers = withToken(model.modifiers, "final");
            return this;
        }

        @Override
        public BeanDefinition.BeanFieldBuilder withGetter() {
            owner.getter(model.name);
            return this;
        }

        @Override
        public BeanDefinition.BeanFieldBuilder withSetter() {
            owner.setter(model.name);
            return this;
        }

        @Override
        public BeanDefinition.BeanFieldBuilder withAccessors() {
            owner.getterAndSetter(model.name);
            return this;
        }

        @Override
        public BeanDefinition done() {
            return owner;
        }

        @Override
        public Object build() {
            return owner.build();
        }
    }

    /**
     * 构造器构建器：{@code withParam / withBody / isPublic}，{@link #done()} 回类构建器。
     */
    public static final class ConstructorBuilder implements BeanDefinition.BeanConstructorBuilder {

        /**
         * 所属类构建器
         */
        private final ScriptBeanBuilder owner;

        /**
         * 构造器模型
         */
        private final ConstructorModel model;

        /**
         * 创建构造器构建器。
         *
         * @param owner 所属类构建器
         * @param model 构造器模型
         */
        ConstructorBuilder(ScriptBeanBuilder owner, ConstructorModel model) {
            this.owner = owner;
            this.model = model;
        }

        @Override
        public BeanDefinition.BeanConstructorBuilder withParam(Class<?> type, String name) {
            return withParam(canonical(type), name);
        }

        @Override
        public BeanDefinition.BeanConstructorBuilder withParam(String type, String name) {
            model.parameters.add(requireType(type) + " " + requireName(name));
            return this;
        }

        @Override
        public BeanDefinition.BeanConstructorBuilder withParam(String declaration) {
            if (declaration == null || declaration.trim().isEmpty()) {
                throw new IllegalArgumentException("形参声明不能为空");
            }
            model.parameters.add(declaration.trim());
            return this;
        }

        /**
         * 追加多个形参声明。
         *
         * @param declarations 形参声明
         * @return 当前构造器构建器
         */
        public ConstructorBuilder withParams(String... declarations) {
            if (declarations != null) {
                for (String declaration : declarations) {
                    withParam(declaration);
                }
            }
            return this;
        }

        @Override
        public BeanDefinition.BeanConstructorBuilder withBody(String body) {
            model.body = wrapBody(body);
            return this;
        }

        @Override
        public BeanDefinition.BeanConstructorBuilder isPublic() {
            model.modifiers = "public";
            return this;
        }

        @Override
        public BeanDefinition done() {
            return owner;
        }
    }

    /**
     * 方法构建器：{@code withReturn / withParam / withBody / withOverrider / isPublic ...}。
     */
    public static final class MethodBuilder implements BeanDefinition.BeanMethodBuilder {

        /**
         * 所属类构建器
         */
        private final ScriptBeanBuilder owner;

        /**
         * 方法名
         */
        private final String name;

        /**
         * 返回类型
         */
        private String returnType = "void";

        /**
         * 修饰符
         */
        private String modifiers = "public";

        /**
         * 形参列表
         */
        private final List<String> parameters = new ArrayList<>();

        /**
         * 抛出异常
         */
        private final List<String> throwsTypes = new ArrayList<>();

        /**
         * 注解
         */
        private final List<String> annotations = new ArrayList<>();

        /**
         * 方法体（已补花括号）
         */
        private String body = "{\n    }";

        /**
         * 创建方法构建器。
         *
         * @param owner 所属类构建器
         * @param name  方法名
         */
        MethodBuilder(ScriptBeanBuilder owner, String name) {
            this.owner = owner;
            this.name = name;
        }

        /**
         * 设置返回类型（源码字符串）。
         *
         * @param type 返回类型
         * @return 当前方法构建器
         */
        @Override
        public BeanMethodBuilder withReturn(String type) {
            this.returnType = requireType(type);
            return this;
        }

        @Override
        public BeanMethodBuilder withReturn(Class<?> type) {
            return withReturn(canonical(type));
        }

        /**
         * 返回 {@code void}。
         *
         * @return 当前方法构建器
         */
        @Override
        public BeanMethodBuilder isVoid() {
            this.returnType = "void";
            return this;
        }

        /**
         * 设置修饰符，如 {@code "public static"}。
         *
         * @param modifiers 修饰符
         * @return 当前方法构建器
         */
        public MethodBuilder withModifier(String modifiers) {
            if (modifiers != null && !modifiers.trim().isEmpty()) {
                this.modifiers = modifiers.trim();
            }
            return this;
        }

        /**
         * 添加注解，如 {@code "Override"}、{@code "Deprecated"}。
         *
         * @param annotation 注解名
         * @return 当前方法构建器
         */
        public MethodBuilder withAnnotation(String annotation) {
            if (annotation != null && !annotation.trim().isEmpty()) {
                annotations.add(annotation.trim());
            }
            return this;
        }

        /**
         * 私有方法。
         *
         * @return 当前方法构建器
         */
        public MethodBuilder isPrivate() {
            this.modifiers = "private";
            return this;
        }

        /**
         * 受保护方法。
         *
         * @return 当前方法构建器
         */
        public MethodBuilder isProtected() {
            this.modifiers = "protected";
            return this;
        }

        /**
         * 包内可见方法。
         *
         * @return 当前方法构建器
         */
        public MethodBuilder isPackagePrivate() {
            this.modifiers = "";
            return this;
        }

        /**
         * final 方法。
         *
         * @return 当前方法构建器
         */
        public MethodBuilder isFinal() {
            this.modifiers = withToken(this.modifiers, "final");
            return this;
        }

        /**
         * 抽象方法（无方法体；实现类必须覆写）。
         *
         * @return 当前方法构建器
         */
        public MethodBuilder isAbstract() {
            this.modifiers = withToken(this.modifiers, "abstract");
            this.body = "";
            return this;
        }

        /**
         * 追加抛出异常（来自 {@link Class}）。
         *
         * @param exception 异常类型
         * @return 当前方法构建器
         */
        public MethodBuilder withThrows(Class<? extends Throwable> exception) {
            withThrows(canonical(exception));
            return this;
        }

        @Override
        public BeanMethodBuilder isPublic() {
            this.modifiers = "public";
            return this;
        }

        @Override
        public BeanMethodBuilder isStatic() {
            this.modifiers = withToken(this.modifiers, "static");
            return this;
        }

        @Override
        public BeanMethodBuilder withParam(Class<?> type, String name) {
            parameters.add(canonical(type) + " " + requireName(name));
            return this;
        }

        @Override
        public BeanMethodBuilder withParam(String type, String name) {
            parameters.add(requireType(type) + " " + requireName(name));
            return this;
        }

        @Override
        public BeanMethodBuilder withParam(String declaration) {
            if (declaration == null || declaration.trim().isEmpty()) {
                throw new IllegalArgumentException("形参声明不能为空");
            }
            parameters.add(declaration.trim());
            return this;
        }

        /**
         * 追加多个形参声明。
         *
         * @param declarations 形参声明
         * @return 当前方法构建器
         */
        public MethodBuilder withParams(String... declarations) {
            if (declarations != null) {
                for (String declaration : declarations) {
                    withParam(declaration);
                }
            }
            return this;
        }

        @Override
        public BeanMethodBuilder withBody(String body) {
            this.body = wrapBody(body);
            return this;
        }

        @Override
        public BeanMethodBuilder withOverrider(String body) {
            withAnnotation("Override");
            this.body = wrapBody(body);
            return this;
        }

        @Override
        public BeanMethodBuilder withOverrider() {
            return withAnnotation("Override");
        }

        @Override
        public boolean isOverrider() {
            return annotations.stream().anyMatch(a -> "Override".equals(a));
        }

        @Override
        public BeanMethodBuilder withThrows(String exception) {
            throwsTypes.add(requireType(exception));
            return this;
        }

        @Override
        public String describe() {
            return name + "(" + String.join(", ", parameters) + ")";
        }

        @Override
        public BeanDefinition done() {
            StringBuilder rendered = new StringBuilder();
            for (String annotation : annotations) {
                rendered.append("    @").append(annotation).append('\n');
            }
            rendered.append("    ").append(modifiers).append(' ').append(returnType).append(' ').append(name)
                    .append('(').append(String.join(", ", parameters)).append(')');
            if (!throwsTypes.isEmpty()) {
                rendered.append(" throws ").append(String.join(", ", throwsTypes));
            }
            rendered.append(' ').append(body == null || body.isEmpty() ? ";" : renderBody(body, "        "));
            owner.addMember(rendered.toString());
            return owner;
        }
    }
}