package com.chua.asm.support.script;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 动态类构建器：链式拼装字段、构造器、getter / setter、带参数方法、实现与继承，
 * 最终编译成对象。
 *
 * <p>所有成员都由字符串或 {@link Class} 描述，{@link #source()} 产出的就是一段
 * 可直接编译的完整类源码。入口是 {@link DynamicScriptMarker#create(String)}：</p>
 *
 * <pre>{@code
 * Object bean = marker.create("demo.Account")
 *         .importType("java.util.*")
 *         .withImplement(java.io.Serializable.class)
 *         .stringField("name").withDefaultValue("\"anonymous\"").withGetter().withSetter().done()
 *         .intField("visits").withGetter().done()
 *         .booleanField("active").withValue(true).isPublic().done()
 *         .constructor().withParam(String.class, "name").withBody("this.name = name;").done()
 *         .method("describe")
 *             .withReturn(String.class)
 *             .withParam(String.class, "prefix")
 *             .withBody("return prefix + name;")
 *             .isPublic()
 *             .done()
 *         .build("zhuge");
 * }</pre>
 *
 * <p>链式入口：</p>
 * <ul>
 *   <li>字段 — {@link #withField(String)} / {@link #stringField(String)} /
 *   {@link #intField(String)} / {@link #booleanField(String)} ... 返回 {@link FieldBuilder}，
 *   可 {@code withType(Class|String)} / {@code withDefaultValue} / {@code withValue} /
 *   {@code isPublic} / {@code isStatic} / {@code withGetter} / {@code withSetter}，
 *   {@link FieldBuilder#done()} 回到类构建器；</li>
 *   <li>构造器 — {@link #constructor()} 返回 {@link ConstructorBuilder}，
 *   可 {@code withParam} / {@code withBody} / {@code isPublic}；</li>
 *   <li>方法 — {@link #method(String)} 返回 {@link MethodBuilder}，
 *   可 {@code withReturn(Class|String)} / {@code returns(...)} / {@code isVoid} /
 *   {@code withParam} / {@code withBody} / {@code withOverrider} / {@code isPublic} /
 *   {@code isStatic} / {@code withThrows}，{@link MethodBuilder#done()} 回到类构建器；</li>
 *   <li>访问器 — {@link #getter(String)} / {@link #setter(String)} /
 *   {@link #getterAndSetter(String)} / {@link #accessors()}；</li>
 *   <li>实现与继承 — {@link #extendsType(Class|String)} / {@link #implementsType} /
 *   {@link #withExtend} / {@link #withImplement}；</li>
 *   <li>import — {@link #importType(String...)} / {@link #importType(Class...)}，
 *   支持 {@code java.util.*} 通配与任意长度。</li>
 * </ul>
 *
 * <p>构建器本身不编译，最后一次 {@link #build(Object...)} / {@link #toClass()} 才交给
 * {@link DynamicScriptMarker}，因此同一构建器可以反复构建（每次都会重新编译）。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
public final class ScriptBeanBuilder {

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
     * 声明一个字段（默认 {@code private}）。
     *
     * @param type 字段类型（可带泛型，如 {@code List<String>}）
     * @param name 字段名
     * @return 当前构建器
     */
    public ScriptBeanBuilder field(String type, String name) {
        FieldModel model = new FieldModel(requireName(name));
        model.type = requireType(type);
        fields.add(model);
        return this;
    }

    /**
     * 按完整声明添加字段，如 {@code private List<String> tags = new ArrayList<>();}。
     *
     * @param declaration 字段声明（结尾分号可省略）
     * @return 当前构建器
     */
    public ScriptBeanBuilder field(String declaration) {
        fields.add(FieldModel.parse(declaration));
        return this;
    }

    /**
     * 开启字段链式构建（类型待定，需 {@code withType}）。
     *
     * @param name 字段名
     * @return 字段构建器
     */
    public FieldBuilder withField(String name) {
        return new FieldBuilder(this, addField(name));
    }

    /**
     * 声明 {@code String} 字段（链式）。
     *
     * @param name 字段名
     * @return 字段构建器
     */
    public FieldBuilder stringField(String name) {
        return new FieldBuilder(this, addField(name)).withType("String");
    }

    /**
     * 声明 {@code int} 字段（链式）。
     *
     * @param name 字段名
     * @return 字段构建器
     */
    public FieldBuilder intField(String name) {
        return new FieldBuilder(this, addField(name)).withType("int");
    }

    /**
     * 声明 {@code long} 字段（链式）。
     *
     * @param name 字段名
     * @return 字段构建器
     */
    public FieldBuilder longField(String name) {
        return new FieldBuilder(this, addField(name)).withType("long");
    }

    /**
     * 声明 {@code double} 字段（链式）。
     *
     * @param name 字段名
     * @return 字段构建器
     */
    public FieldBuilder doubleField(String name) {
        return new FieldBuilder(this, addField(name)).withType("double");
    }

    /**
     * 声明 {@code boolean} 字段（链式）。
     *
     * @param name 字段名
     * @return 字段构建器
     */
    public FieldBuilder booleanField(String name) {
        return new FieldBuilder(this, addField(name)).withType("boolean");
    }

    /**
     * 声明任意类型字段（链式），类型来自 {@link Class}。
     *
     * @param type 字段类型
     * @param name 字段名
     * @return 字段构建器
     */
    public FieldBuilder objectField(Class<?> type, String name) {
        return new FieldBuilder(this, addField(name)).withType(canonical(type));
    }

    /**
     * 声明任意类型字段（链式），类型来自字符串。
     *
     * @param type 字段类型
     * @param name 字段名
     * @return 字段构建器
     */
    public FieldBuilder objectField(String type, String name) {
        return new FieldBuilder(this, addField(name)).withType(type);
    }

    /**
     * 生成字段的 getter，{@code boolean} 字段生成 {@code isXxx}。
     *
     * @param fieldName 已声明字段名
     * @return 当前构建器
     */
    public ScriptBeanBuilder getter(String fieldName) {
        getterFields.add(requireField(fieldName).name);
        return this;
    }

    /**
     * 生成字段的 setter。
     *
     * @param fieldName 已声明字段名
     * @return 当前构建器
     */
    public ScriptBeanBuilder setter(String fieldName) {
        setterFields.add(requireField(fieldName).name);
        return this;
    }

    /**
     * 同时生成字段的 getter 与 setter。
     *
     * @param fieldName 已声明字段名
     * @return 当前构建器
     */
    public ScriptBeanBuilder getterAndSetter(String fieldName) {
        return getter(fieldName).setter(fieldName);
    }

    /**
     * {@link #getterAndSetter(String)} 的别名。
     *
     * @param fieldName 已声明字段名
     * @return 当前构建器
     */
    public ScriptBeanBuilder getterAndSetting(String fieldName) {
        return getterAndSetter(fieldName);
    }

    /**
     * 生成全部字段的 getter 与 setter。
     *
     * @return 当前构建器
     */
    public ScriptBeanBuilder accessors() {
        for (FieldModel model : List.copyOf(fields)) {
            getterFields.add(model.name);
            setterFields.add(model.name);
        }
        return this;
    }

    /**
     * 声明构造器（形参列表源码 + 方法体）。
     *
     * @param parameters 形参列表源码，如 {@code "String name, int age"}
     * @param body       方法体，允许不带花括号
     * @return 当前构建器
     */
    public ScriptBeanBuilder constructor(String parameters, String body) {
        ConstructorModel model = new ConstructorModel();
        if (parameters != null && !parameters.trim().isEmpty()) {
            model.parameters.addAll(Arrays.asList(parameters.split("\\s*,\\s*")));
        }
        model.body = wrapBody(body);
        constructors.add(model);
        return this;
    }

    /**
     * 开启构造器链式构建：{@code withParam / withBody / isPublic / done}。
     *
     * @return 构造器构建器
     */
    public ConstructorBuilder constructor() {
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
    public ConstructorBuilder noArgConstructor() {
        return constructor();
    }

    /**
     * 声明带指定参数的构造器（快捷方式）：每个参数形如 {@code "String name"}。
     *
     * @param parameters 形参声明源码，如 {@code "String name"}, {@code "int age"}
     * @return 构造器构建器
     */
    public ConstructorBuilder constructorWithParams(String... parameters) {
        ConstructorBuilder builder = constructor();
        builder.withParams(parameters);
        return builder;
    }

    /**
     * 声明带指定参数的构造器（快捷方式，空参数等价无参）：{@code new String[]{}}。
     *
     * @param parameters 形参声明源码，如 {@code "String name"}, {@code "int age"}
     * @return 构造器构建器
     */
    public ConstructorBuilder constructorWithParams(Object... parameters) {
        ConstructorBuilder builder = constructor();
        if (parameters != null) {
            for (Object parameter : parameters) {
                if (parameter != null) {
                    builder.withParam(parameter.toString());
                }
            }
        }
        return builder;
    }

    /**
     * 原样添加一个方法声明，如 {@code public int bump() { return ++n; }}。
     *
     * @param declaration 方法声明
     * @return 当前构建器
     */
    public ScriptBeanBuilder methodDeclaration(String declaration) {
        if (declaration == null || declaration.trim().isEmpty()) {
            throw new IllegalArgumentException("方法声明不能为空");
        }
        methods.add("    " + declaration.trim());
        return this;
    }

    /**
     * 开启链式方法构建：{@code withReturn / withParam / withBody / withOverrider / isPublic ...}。
     *
     * @param name   方法名
     * @param params 形参列表源码，可省略
     * @return 方法构建器
     */
    public MethodBuilder method(String name, String... params) {
        MethodBuilder builder = new MethodBuilder(this, requireName(name));
        for (String param : params) {
            builder.withParam(param);
        }
        return builder;
    }

    /**
     * 添加 import；单个类型、多个类型、{@code java.util.*} 通配都支持，重复只保留一次。
     *
     * @param type 全限定类型名
     * @return 当前构建器
     */
    public ScriptBeanBuilder importType(String type) {
        String value = requireType(type);
        if (!imports.contains(value)) {
            imports.add(value);
        }
        return this;
    }

    /**
     * 批量添加 import，长度不限。
     *
     * @param types 全限定类型名，支持 {@code xxx.*}
     * @return 当前构建器
     */
    public ScriptBeanBuilder importType(String... types) {
        if (types != null) {
            for (String type : types) {
                importType(type);
            }
        }
        return this;
    }

    /**
     * 按 {@link Class} 添加 import。
     *
     * @param types 类型，长度不限
     * @return 当前构建器
     */
    public ScriptBeanBuilder importType(Class<?>... types) {
        if (types != null) {
            for (Class<?> type : types) {
                importType(canonical(type));
            }
        }
        return this;
    }

    /**
     * 设置父类。
     *
     * @param type 父类（可带泛型）
     * @return 当前构建器
     */
    public ScriptBeanBuilder extendsType(String type) {
        this.extendType = requireType(type);
        return this;
    }

    /**
     * 设置父类（来自 {@link Class}）。
     *
     * @param type 父类
     * @return 当前构建器
     */
    public ScriptBeanBuilder extendsType(Class<?> type) {
        return extendsType(canonical(type));
    }

    /**
     * {@link #extendsType(String)} 的链式别名。
     *
     * @param type 父类
     * @return 当前构建器
     */
    public ScriptBeanBuilder withExtend(String type) {
        return extendsType(type);
    }

    /**
     * {@link #extendsType(Class)} 的链式别名。
     *
     * @param type 父类
     * @return 当前构建器
     */
    public ScriptBeanBuilder withExtend(Class<?> type) {
        return extendsType(type);
    }

    /**
     * 添加实现接口。
     *
     * @param type 接口类型（可带泛型）
     * @return 当前构建器
     */
    public ScriptBeanBuilder implementsType(String type) {
        this.interfaceTypes.add(requireType(type));
        return this;
    }

    /**
     * 添加实现接口（来自 {@link Class}）。
     *
     * @param type 接口类型
     * @return 当前构建器
     */
    public ScriptBeanBuilder implementsType(Class<?> type) {
        return implementsType(canonical(type));
    }

    /**
     * 批量添加实现接口，长度不限。
     *
     * @param types 接口类型
     * @return 当前构建器
     */
    public ScriptBeanBuilder implementsType(String... types) {
        if (types != null) {
            for (String type : types) {
                implementsType(type);
            }
        }
        return this;
    }

    /**
     * {@link #implementsType(String)} 的链式别名。
     *
     * @param types 接口类型，长度不限
     * @return 当前构建器
     */
    public ScriptBeanBuilder withImplement(String... types) {
        return implementsType(types);
    }

    /**
     * {@link #implementsType(String)} 的链式别名（来自 {@link Class}）。
     *
     * @param types 接口类型，长度不限
     * @return 当前构建器
     */
    public ScriptBeanBuilder withImplement(Class<?>... types) {
        return importType(types).implementsType(canonical(types));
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
     * 编译并实例化（无构造参数）。
     *
     * @return 对象实例
     */
    public Object build() {
        return marker.createObject(source());
    }

    /**
     * 编译并按构造参数实例化。
     *
     * @param args 构造器参数
     * @return 对象实例
     */
    public Object build(Object... args) {
        return marker.createObject(source(), args == null ? new Object[0] : args);
    }

    /**
     * 只编译成 Class（不实例化）。
     *
     * @return 编译类
     */
    public Class<?> toClass() {
        return marker.compile(source());
    }

    /**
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
        throw new IllegalStateException("未声明字段: " + name + "，请先调用 field(...) / withField(...)");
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
     * 字段构建器：{@code withType / withDefaultValue / isPublic / withGetter ...}，{@link #done()} 回类构建器。
     */
    public static final class FieldBuilder {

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

        /**
         * 设置字段类型。
         *
         * @param type 类型源码
         * @return 当前字段构建器
         */
        public FieldBuilder withType(String type) {
            model.type = requireType(type);
            return this;
        }

        /**
         * 设置字段类型（来自 {@link Class}）。
         *
         * @param type 类型
         * @return 当前字段构建器
         */
        public FieldBuilder withType(Class<?> type) {
            return withType(canonical(type));
        }

        /**
         * 设置默认值（代码表达式，如 {@code "\"x\""}、{@code "new ArrayList<>()"}）。
         *
         * @param expression 表达式
         * @return 当前字段构建器
         */
        public FieldBuilder withDefaultValue(String expression) {
            model.defaultValue = expression == null ? null : expression.trim();
            return this;
        }

        /**
         * 设置默认值（按 Java 字面量渲染：字符串自动加引号，数字 / 布尔 / 字符 / 枚举直接输出）。
         *
         * @param value 字面量
         * @return 当前字段构建器
         */
        public FieldBuilder withValue(Object value) {
            model.defaultValue = literal(value);
            return this;
        }

        /**
         * {@link #withValue(Object)} 的别名。
         *
         * @param value 字面量
         * @return 当前字段构建器
         */
        public FieldBuilder withDefault(Object value) {
            return withValue(value);
        }

        /**
         * 设置修饰符，如 {@code "public static"}。
         *
         * @param modifiers 修饰符
         * @return 当前字段构建器
         */
        public FieldBuilder withModifier(String modifiers) {
            if (modifiers != null && !modifiers.trim().isEmpty()) {
                model.modifiers = modifiers.trim();
            }
            return this;
        }

        /**
         * 追加修饰符。
         *
         * @param token 修饰符
         * @return 当前字段构建器
         */
        public FieldBuilder withModifierToken(String token) {
            model.modifiers = withToken(model.modifiers, token);
            return this;
        }

        /**
         * 公有的。
         *
         * @return 当前字段构建器
         */
        public FieldBuilder isPublic() {
            return withModifier("public");
        }

        /**
         * 私有的。
         *
         * @return 当前字段构建器
         */
        public FieldBuilder isPrivate() {
            return withModifier("private");
        }

        /**
         * 包内可见。
         *
         * @return 当前字段构建器
         */
        public FieldBuilder isPackagePrivate() {
            return withModifier("");
        }

        /**
         * 受保护的。
         *
         * @return 当前字段构建器
         */
        public FieldBuilder isProtected() {
            return withModifier("protected");
        }

        /**
         * 静态字段。
         *
         * @return 当前字段构建器
         */
        public FieldBuilder isStatic() {
            return withModifierToken("static");
        }

        /**
         * final 字段。
         *
         * @return 当前字段构建器
         */
        public FieldBuilder isFinal() {
            return withModifierToken("final");
        }

        /**
         * 生成 getter。
         *
         * @return 当前字段构建器
         */
        public FieldBuilder withGetter() {
            owner.getter(model.name);
            return this;
        }

        /**
         * 生成 setter。
         *
         * @return 当前字段构建器
         */
        public FieldBuilder withSetter() {
            owner.setter(model.name);
            return this;
        }

        /**
         * 同时生成 getter 与 setter。
         *
         * @return 当前字段构建器
         */
        public FieldBuilder withAccessors() {
            owner.getterAndSetter(model.name);
            return this;
        }

        /**
         * 完成字段构建，回到类构建器。
         *
         * @return 类构建器
         */
        public ScriptBeanBuilder done() {
            return owner;
        }

        /**
         * {@link #done()} 的旧名，请改用 {@link #done()}。
         *
         * @return 类构建器
         * @deprecated 请用 {@link #done()}
         */
        @Deprecated
        public ScriptBeanBuilder end() {
            return owner;
        }
    }

    /**
     * 构造器构建器：{@code withParam / withBody / isPublic}，{@link #done()} 回类构建器。
     */
    public static final class ConstructorBuilder {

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

        /**
         * 追加形参。
         *
         * @param type 形参类型
         * @param name 形参名
         * @return 当前构造器构建器
         */
        public ConstructorBuilder withParam(String type, String name) {
            model.parameters.add(requireType(type) + " " + requireName(name));
            return this;
        }

        /**
         * 追加形参（类型来自 {@link Class}）。
         *
         * @param type 形参类型
         * @param name 形参名
         * @return 当前构造器构建器
         */
        public ConstructorBuilder withParam(Class<?> type, String name) {
            return withParam(canonical(type), name);
        }

        /**
         * 追加剧形参声明，如 {@code "String name"}。
         *
         * @param declaration 形参声明
         * @return 当前构造器构建器
         */
        public ConstructorBuilder withParam(String declaration) {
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

        /**
         * 设置方法体。
         *
         * @param body 方法体
         * @return 当前构造器构建器
         */
        public ConstructorBuilder withBody(String body) {
            model.body = wrapBody(body);
            return this;
        }

        /**
         * 追加抛出异常。
         *
         * @param exception 异常类型
         * @return 当前构造器构建器
         */
        public ConstructorBuilder withThrows(String exception) {
            model.throwsTypes.add(requireType(exception));
            return this;
        }

        /**
         * 追加抛出异常（来自 {@link Class}）。
         *
         * @param exception 异常类型
         * @return 当前构造器构建器
         */
        public ConstructorBuilder withThrows(Class<? extends Throwable> exception) {
            return withThrows(canonical(exception));
        }

        /**
         * 添加注解，如 {@code "Deprecated"}。
         *
         * @param annotation 注解名
         * @return 当前构造器构建器
         */
        public ConstructorBuilder withAnnotation(String annotation) {
            if (annotation != null && !annotation.trim().isEmpty()) {
                model.annotations.add(annotation.trim());
            }
            return this;
        }

        /**
         * 公有构造器。
         *
         * @return 当前构造器构建器
         */
        public ConstructorBuilder isPublic() {
            model.modifiers = "public";
            return this;
        }

        /**
         * 私有构造器。
         *
         * @return 当前构造器构建器
         */
        public ConstructorBuilder isPrivate() {
            model.modifiers = "private";
            return this;
        }

        /**
         * 受保护构造器。
         *
         * @return 当前构造器构建器
         */
        public ConstructorBuilder isProtected() {
            model.modifiers = "protected";
            return this;
        }

        /**
         * 完成构造器构建，回到类构建器。
         *
         * @return 类构建器
         */
        public ScriptBeanBuilder done() {
            return owner;
        }

        /**
         * {@link #done()} 的旧名，请改用 {@link #done()}。
         *
         * @return 类构建器
         * @deprecated 请用 {@link #done()}
         */
        @Deprecated
        public ScriptBeanBuilder end() {
            return owner;
        }
    }

    /**
     * 方法构建器：{@code withReturn / withParam / withBody / withOverrider / isPublic ...}。
     */
    public static final class MethodBuilder {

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
         * 设置返回类型。
         *
         * @param type 返回类型
         * @return 当前方法构建器
         */
        public MethodBuilder returns(String type) {
            this.returnType = requireType(type);
            return this;
        }

        /**
         * 设置返回类型（来自 {@link Class}）。
         *
         * @param type 返回类型
         * @return 当前方法构建器
         */
        public MethodBuilder returns(Class<?> type) {
            return returns(canonical(type));
        }

        /**
         * {@link #returns(String)} 的链式别名。
         *
         * @param type 返回类型
         * @return 当前方法构建器
         */
        public MethodBuilder withReturn(String type) {
            return returns(type);
        }

        /**
         * {@link #returns(Class)} 的链式别名。
         *
         * @param type 返回类型
         * @return 当前方法构建器
         */
        public MethodBuilder withReturn(Class<?> type) {
            return returns(type);
        }

        /**
         * 返回 {@code void}。
         *
         * @return 当前方法构建器
         */
        public MethodBuilder isVoid() {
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
         * 追加修饰符。
         *
         * @param token 修饰符
         * @return 当前方法构建器
         */
        public MethodBuilder withModifierToken(String token) {
            this.modifiers = withToken(this.modifiers, token);
            return this;
        }

        /**
         * 公有方法。
         *
         * @return 当前方法构建器
         */
        public MethodBuilder isPublic() {
            this.modifiers = "public";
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
         * 静态方法。
         *
         * @return 当前方法构建器
         */
        public MethodBuilder isStatic() {
            return withModifierToken("static");
        }

        /**
         * final 方法。
         *
         * @return 当前方法构建器
         */
        public MethodBuilder isFinal() {
            return withModifierToken("final");
        }

        /**
         * 抽象方法（无方法体；实现类必须覆写）。
         *
         * @return 当前方法构建器
         */
        public MethodBuilder isAbstract() {
            withModifierToken("abstract");
            this.body = "";
            return this;
        }

        /**
         * 追加形参。
         *
         * @param type 形参类型
         * @param name 形参名
         * @return 当前方法构建器
         */
        public MethodBuilder param(String type, String name) {
            parameters.add(requireType(type) + " " + requireName(name));
            return this;
        }

        /**
         * 追加形参声明，如 {@code "String who"} 或 {@code "int... ids"}。
         *
         * @param declaration 形参声明
         * @return 当前方法构建器
         */
        public MethodBuilder param(String declaration) {
            if (declaration == null || declaration.trim().isEmpty()) {
                throw new IllegalArgumentException("形参声明不能为空");
            }
            parameters.add(declaration.trim());
            return this;
        }

        /**
         * 追加形参（{@code withParam} 风格）。
         *
         * @param type 形参类型
         * @param name 形参名
         * @return 当前方法构建器
         */
        public MethodBuilder withParam(String type, String name) {
            return param(type, name);
        }

        /**
         * 追加形参（{@code withParam} 风格，类型来自 {@link Class}）。
         *
         * @param type 形参类型
         * @param name 形参名
         * @return 当前方法构建器
         */
        public MethodBuilder withParam(Class<?> type, String name) {
            return param(canonical(type), name);
        }

        /**
         * 追加剧形参声明（{@code withParam} 风格）。
         *
         * @param declaration 形参声明
         * @return 当前方法构建器
         */
        public MethodBuilder withParam(String declaration) {
            return param(declaration);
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

        /**
         * 设置方法体，不带花括号也会自动补齐。
         *
         * @param body 方法体
         * @return 当前方法构建器
         */
        public MethodBuilder body(String body) {
            this.body = wrapBody(body);
            return this;
        }

        /**
         * {@link #body(String)} 的链式别名。
         *
         * @param body 方法体
         * @return 当前方法构建器
         */
        public MethodBuilder withBody(String body) {
            return body(body);
        }

        /**
         * 覆写方法体：自动加 {@code @Override}，方法体通常写 {@code super.xxx(...)}。
         *
         * @param body 覆写方法体
         * @return 当前方法构建器
         */
        public MethodBuilder withOverrider(String body) {
            withAnnotation("Override");
            return body(body);
        }

        /**
         * 标记为覆写（只加 {@code @Override}，方法体另行 {@code withBody}）。
         *
         * @return 当前方法构建器
         */
        public MethodBuilder withOverrider() {
            return withAnnotation("Override");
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
         * 追加抛出异常。
         *
         * @param exception 异常类型
         * @return 当前方法构建器
         */
        public MethodBuilder withThrows(String exception) {
            throwsTypes.add(requireType(exception));
            return this;
        }

        /**
         * 追加抛出异常（来自 {@link Class}）。
         *
         * @param exception 异常类型
         * @return 当前方法构建器
         */
        public MethodBuilder withThrows(Class<? extends Throwable> exception) {
            return withThrows(canonical(exception));
        }

        /**
         * 完成方法构建，把方法加入类构建器，回到类构建器。
         *
         * @return 类构建器
         */
        public ScriptBeanBuilder done() {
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

        /**
         * {@link #done()} 的旧名，请改用 {@link #done()}。
         *
         * @return 类构建器
         * @deprecated 请用 {@link #done()}
         */
        @Deprecated
        public ScriptBeanBuilder end() {
            return done();
        }
    }
}