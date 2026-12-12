package com.chua.common.support.lang.script.marker;

import java.lang.reflect.Method;
import java.util.function.Function;

/**
 * 动态类构建器门户（Contract 层）：链式拼装字段、构造器、getter / setter、带参数方法，
 * 最后编译成对象或接口代理。
 *
 * <p>调用方只面向本接口取实例：{@code ServiceProvider.of(ScriptMarker.class).getExtension("dynamic")}
 * 拿到标记器后 {@code create(className)} 返回本门户实现，整条链不依赖具体实现类。
 * `withXxx` 风格贯穿全程；字段 / 构造器 / 方法子构建器分别由
 * {@link BeanFieldBuilder} / {@link BeanConstructorBuilder} / {@link BeanMethodBuilder} 承载，
 * 子构建器以 {@code done()} 回到本门户继续链式。</p>
 *
 * <p>核心用法：</p>
 * <pre>{@code
 * BeanDefinition definition = marker.create("demo.Account")
 *         .importType("java.util.*")
 *         .implementsType(java.io.Serializable.class)
 *         .field("name").string().withDefaultValue("\"anonymous\"").withGetter().withAccessors().done()
 *         .field("visits").intType().withGetter().setter().done()
 *         .booleanField("active").withValue(true).isPublic().done()
 *         .constructor().withParam(String.class, "name").withBody("this.name = name;").done()
 *         .method("describe").withReturn(String.class).withParam(String.class, "prefix")
 *             .withBody("return prefix + name;")
 *             .done()
 *         .done();
 * Object bean = definition.build("zhuge");
 * Supplier<String> proxied = definition.buildAs(java.util.function.Supplier.class);
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.53
 * @see ScriptMarker
 */
public interface BeanDefinition {

    /**
     * 声明字段（默认 {@code private}），返回字段链式构建器。
     *
     * @param name 字段名
     * @return 字段构建器
     */
    BeanFieldBuilder field(String name);

    /**
     * 声明 {@code String} 字段（链式快捷）。
     *
     * @param name 字段名
     * @return 字段构建器
     */
    BeanFieldBuilder stringField(String name);

    /**
     * 声明 {@code int} 字段（链式快捷）。
     *
     * @param name 字段名
     * @return 字段构建器
     */
    BeanFieldBuilder intField(String name);

    /**
     * 声明 {@code long} 字段（链式快捷）。
     *
     * @param name 字段名
     * @return 字段构建器
     */
    BeanFieldBuilder longField(String name);

    /**
     * 声明 {@code double} 字段（链式快捷）。
     *
     * @param name 字段名
     * @return 字段构建器
     */
    BeanFieldBuilder doubleField(String name);

    /**
     * 声明 {@code boolean} 字段（链式快捷）。
     *
     * @param name 字段名
     * @return 字段构建器
     */
    BeanFieldBuilder booleanField(String name);

    /**
     * 按完整声明添加字段，如 {@code private List<String> tags = new ArrayList<>();}。
     *
     * @param declaration 字段声明
     * @return 当前构建器
     */
    BeanDefinition fieldDeclaration(String declaration);

    /**
     * 生成字段的 getter（{@code boolean} 字段生成 {@code isXxx}）。
     *
     * @param fieldName 已声明字段名
     * @return 当前构建器
     */
    BeanDefinition getter(String fieldName);

    /**
     * 生成字段的 setter。
     *
     * @param fieldName 已声明字段名
     * @return 当前构建器
     */
    BeanDefinition setter(String fieldName);

    /**
     * 同时生成字段的 getter 与 setter。
     *
     * @param fieldName 已声明字段名
     * @return 当前构建器
     */
    BeanDefinition getterAndSetter(String fieldName);

    /**
     * 生成全部字段的 getter 与 setter。
     *
     * @return 当前构建器
     */
    BeanDefinition accessors();

    /**
     * 开启构造器链式构建：{@code withParam / withBody / isPublic}。
     *
     * @return 构造器构建器
     */
    BeanConstructorBuilder constructor();

    /**
     * 无参构造器快捷入口（空体或继续 {@code withBody}）。
     *
     * @return 构造器构建器
     */
    BeanConstructorBuilder noArgConstructor();

    /**
     * 带指定参数的构造器快捷入口：形参如 {@code "String name"}。
     *
     * @param parameters 形参声明
     * @return 构造器构建器
     */
    BeanConstructorBuilder constructorWithParams(String... parameters);

    /**
     * 开启链式方法构建：{@code withReturn / withParam / withBody / withOverrider / isPublic ...}。
     *
     * @param name   方法名
     * @param params 形参声明，可省略
     * @return 方法构建器
     */
    BeanMethodBuilder method(String name, String... params);

    /**
     * 添加 import；支持 {@code java.util.*} 通配与任意长度。
     *
     * @param types 全限定类型名或通配
     * @return 当前构建器
     */
    BeanDefinition importType(String... types);

    /**
     * 按 {@link Class} 添加 import。
     *
     * @param types 类型，长度不限
     * @return 当前构建器
     */
    BeanDefinition importType(Class<?>... types);

    /**
     * 设置父类。
     *
     * @param type 父类（可带泛型）
     * @return 当前构建器
     */
    BeanDefinition extendsType(String type);

    /**
     * 设置父类（来自 {@link Class}）。
     *
     * @param type 父类
     * @return 当前构建器
     */
    BeanDefinition extendsType(Class<?> type);

    /**
     * 添加实现接口。
     *
     * @param type 接口类型
     * @return 当前构建器
     */
    BeanDefinition implementsType(String type);

    /**
     * 添加实现接口（来自 {@link Class}）。
     *
     * @param type 接口类型
     * @return 当前构建器
     */
    BeanDefinition implementsType(Class<?> type);

    /**
     * 批量添加实现接口，长度不限。
     *
     * @param types 接口类型
     * @return 当前构建器
     */
    BeanDefinition implementsType(String... types);

    /**
     * 按 {@link Class} 批量添加实现接口。
     *
     * @param types 接口类型，长度不限
     * @return 当前构建器
     */
    BeanDefinition implementsType(Class<?>... types);

    /**
     * 设置父类加载器：动态类在该加载器下编译（默认取动态标记器的父加载器，
     * 通常是线程上下文类加载器）。跨类加载器引用宿主接口时必须设置，
     * 否则动态侧拿到的接口 {@code Class} 与语义接口实例不是同一个类。
     *
     * @param parentClassLoader 父类加载器；null 表示清除显式设置、回落默认
     * @return 当前构建器
     */
    BeanDefinition withClassLoader(ClassLoader parentClassLoader);

    /**
     * 设置接口映射：把「语义接口」对到「动态侧实现类」。
     *
     * <p>配置后 {@link #buildAs(Class)} 返回的代理在语义接口侧可用（{@code instanceof}、
     * 直接转型都成立），内部统一走 {@link Function 反射桥} 调动态实现；
     * 映射给定的接口与 {@code implements} 无关，可单配、可叠加。
     * 未配置的接口直接走兜底（动态实现不是该接口时按同名方法桥接）。</p>
     *
     * @param semanticInterface 语义接口（代理要暴露的类型）
     * @param dynamicImpl       动态侧实现类（须该接口的方法都能在动态实现上找到）
     * @return 当前构建器
     */
    BeanDefinition withMapping(Class<?> semanticInterface, Class<?> dynamicImpl);

    /**
     * 设置兜底：构建 / 调用失败时的默认返回或默认对象。
     *
     * <p>语义：编译失败、构造失败、接口桥接找不到方法时，
     * {@link #build(Object...)} 回落到本值；接口调用失败时
     * {@link #buildAs(Class)} 的代理回落到本值（本值须实现语义接口）。
     * 区别于「静默吞异常」——兜底值是可配置的真实对象，由调用方决定。</p>
     *
     * @param fallback 兜底值，可为 null（等价关闭）
     * @return 当前构建器
     */
    BeanDefinition withFallback(Object fallback);

    /**
     * 生成完整类源码。
     *
     * @return 可直接编译的类源码
     */
    String source();

    /**
     * 编译并实例化（无构造参数）；失败时回落 {@link #withFallback(Object)} 兜底值。
     *
     * @return 对象实例
     */
    Object build();

    /**
     * 编译并按构造参数实例化；失败时回落兜底值。
     *
     * @param args 构造器参数
     * @return 对象实例
     */
    Object build(Object... args);

    /**
     * 编译后按语义接口返回代理：{@code instanceof} 语义接口成立，
     * 方法经内部反射桥调动态实现；未配置 {@link #withMapping} 时按动态实现类型桥接。
     *
     * @param semanticInterface 语义接口
     * @param <T>               接口类型
     * @return 接口代理（已实现语义接口）
     */
    <T> T buildAs(Class<T> semanticInterface);

    /**
     * 只编译成 Class（不实例化）。
     *
     * @return 编译类
     */
    Class<?> toClass();

    /**
     * 完成（收尾、回到可继续链式状态）。子构建器经 {@code done()} 回到这里。
     *
     * @return 当前构建器
     */
    BeanDefinition done();

    /**
     * 字段子构建器：类型 / 默认值 / 访问器全在链上，{@link #done()} 回 {@link BeanDefinition}。
     *
     * @param <B> 链式实现类型（实现类返回自身以便继续泛型链）
     */
    interface BeanFieldBuilder {

        /**
         * 字段类型（源码字符串，可带泛型）。
         *
         * @param type 类型源码
         * @return 当前子构建器
         */
        BeanFieldBuilder withType(String type);

        /**
         * 字段类型（来自 {@link Class}）。
         *
         * @param type 类型
         * @return 当前子构建器
         */
        BeanFieldBuilder withType(Class<?> type);

        /**
         * {@code String} 类型快捷。
         *
         * @return 当前子构建器
         */
        BeanFieldBuilder string();

        /**
         * {@code int} 类型快捷。
         *
         * @return 当前子构建器
         */
        BeanFieldBuilder intType();

        /**
         * {@code long} 类型快捷。
         *
         * @return 当前子构建器
         */
        BeanFieldBuilder longType();

        /**
         * {@code double} 类型快捷。
         *
         * @return 当前子构建器
         */
        BeanFieldBuilder doubleType();

        /**
         * {@code boolean} 类型快捷。
         *
         * @return 当前子构建器
         */
        BeanFieldBuilder booleanType();

        /**
         * 默认值（代码表达式，如 {@code "\"x\""}、{@code "new ArrayList<>()"}）。
         *
         * @param expression 表达式
         * @return 当前子构建器
         */
        BeanFieldBuilder withDefaultValue(String expression);

        /**
         * 默认值（按 Java 字面量渲染：字符串加引号，数字 / 布尔 / 字符 / 枚举按字面量输出）。
         *
         * @param value 字面量
         * @return 当前子构建器
         */
        BeanFieldBuilder withValue(Object value);

        /**
         * 修饰符，如 {@code "public static"}。
         *
         * @param modifiers 修饰符
         * @return 当前子构建器
         */
        BeanFieldBuilder withModifier(String modifiers);

        /**
         * 公有字段。
         *
         * @return 当前子构建器
         */
        BeanFieldBuilder isPublic();

        /**
         * 私有字段。
         *
         * @return 当前子构建器
         */
        BeanFieldBuilder isPrivate();

        /**
         * 包内可见字段。
         *
         * @return 当前子构建器
         */
        BeanFieldBuilder isPackagePrivate();

        /**
         * 受保护字段。
         *
         * @return 当前子构建器
         */
        BeanFieldBuilder isProtected();

        /**
         * 静态字段。
         *
         * @return 当前子构建器
         */
        BeanFieldBuilder isStatic();

        /**
         * final 字段。
         *
         * @return 当前子构建器
         */
        BeanFieldBuilder isFinal();

        /**
         * 生成 getter。
         *
         * @return 当前子构建器
         */
        BeanFieldBuilder withGetter();

        /**
         * 生成 setter。
         *
         * @return 当前子构建器
         */
        BeanFieldBuilder withSetter();

        /**
         * 同时生成 getter 与 setter。
         *
         * @return 当前子构建器
         */
        BeanFieldBuilder withAccessors();

        /**
         * 完成字段，回到类构建器。
         *
         * @return 类构建器
         */
        BeanDefinition done();

        /**
         * 在 {@link #done()} 基础上补无参构造器并直接构建（{@code field(...).xxx.done().build()} 的简化入口）。
         *
         * @return 文档示例里的简写：完成字段后直接构建对象
         */
        Object build();
    }

    /**
     * 构造器子构建器：{@code withParam / withBody / isPublic}，{@link #done()} 回 {@link BeanDefinition}。
     */
    interface BeanConstructorBuilder {

        /**
         * 追加形参（类型来自 {@link Class}）。
         *
         * @param type 形参类型
         * @param name 形参名
         * @return 当前子构建器
         */
        BeanConstructorBuilder withParam(Class<?> type, String name);

        /**
         * 追加形参（类型来自源码字符串）。
         *
         * @param type 形参类型
         * @param name 形参名
         * @return 当前子构建器
         */
        BeanConstructorBuilder withParam(String type, String name);

        /**
         * 追加形参声明，如 {@code "String name"}。
         *
         * @param declaration 形参声明
         * @return 当前子构建器
         */
        BeanConstructorBuilder withParam(String declaration);

        /**
         * 设置方法体。
         *
         * @param body 方法体
         * @return 当前子构建器
         */
        BeanConstructorBuilder withBody(String body);

        /**
         * 公有构造器。
         *
         * @return 当前子构建器
         */
        BeanConstructorBuilder isPublic();

        /**
         * 完成构造器，回到类构建器。
         *
         * @return 类构建器
         */
        BeanDefinition done();
    }

    /**
     * 方法子构建器：{@code withReturn / withParam / withBody / withOverrider / isPublic ...}。
     */
    interface BeanMethodBuilder {

        /**
         * 设置返回类型（源码字符串）。
         *
         * @param type 返回类型
         * @return 当前子构建器
         */
        BeanMethodBuilder withReturn(String type);

        /**
         * 设置返回类型（来自 {@link Class}）。
         *
         * @param type 返回类型
         * @return 当前子构建器
         */
        BeanMethodBuilder withReturn(Class<?> type);

        /**
         * 返回 {@code void}。
         *
         * @return 当前子构建器
         */
        BeanMethodBuilder isVoid();

        /**
         * 追加形参（类型来自 {@link Class}）。
         *
         * @param type 形参类型
         * @param name 形参名
         * @return 当前子构建器
         */
        BeanMethodBuilder withParam(Class<?> type, String name);

        /**
         * 追加形参（类型来自源码字符串）。
         *
         * @param type 形参类型
         * @param name 形参名
         * @return 当前子构建器
         */
        BeanMethodBuilder withParam(String type, String name);

        /**
         * 追加形参声明，如 {@code "String name"}。
         *
         * @param declaration 形参声明
         * @return 当前子构建器
         */
        BeanMethodBuilder withParam(String declaration);

        /**
         * 设置方法体。
         *
         * @param body 方法体
         * @return 当前子构建器
         */
        BeanMethodBuilder withBody(String body);

        /**
         * 覆写方法体：自动加 {@code @Override}，方法体写实现逻辑（通常 {@code super.xxx(...)}）。
         *
         * <p>与 {@link #withBody(String)} 区分：{@code withBody} 是普通方法体；
         * {@code withOverrider} 标记「此前已有父类/接口方法」并让实现补全。</p>
         *
         * @param body 覆写方法体
         * @return 当前子构建器
         */
        BeanMethodBuilder withOverrider(String body);

        /**
         * 标记为覆写（只加 {@code @Override}，方法体用 {@link #withBody(String)}）。
         *
         * @return 当前子构建器
         */
        BeanMethodBuilder withOverrider();

        /**
         * 是否为覆写语义（{@link #withOverrider} 已调用）。
         *
         * @return 是返回 true
         */
        boolean isOverrider();

        /**
         * 公有方法。
         *
         * @return 当前子构建器
         */
        BeanMethodBuilder isPublic();

        /**
         * 静态方法。
         *
         * @return 当前子构建器
         */
        BeanMethodBuilder isStatic();

        /**
         * 追加抛出异常（源码字符串）。
         *
         * @param exception 异常类型
         * @return 当前子构建器
         */
        BeanMethodBuilder withThrows(String exception);

        /**
         * 返回方法描述（名称 + 形参）。
         *
         * @return 描述串，如 {@code "hello(String)"}
         */
        String describe();

        /**
         * 完成方法，回到类构建器。
         *
         * @return 类构建器
         */
        BeanDefinition done();
    }
}
