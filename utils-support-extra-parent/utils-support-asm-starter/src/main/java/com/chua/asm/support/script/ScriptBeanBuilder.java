package com.chua.asm.support.script;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 动态类构建器：链式拼装字段、构造器、getter / setter 与带参数方法，最终编译成对象。
 *
 * <p>所有成员都由字符串描述，{@link #source()} 产出的就是一段可直接编译的完整类源码。
 * 入口是 {@link DynamicScriptMarker#create(String)}：</p>
 *
 * <pre>{@code
 * Object bean = marker.create("demo.Account")
 *         .field("String", "name")
 *         .field("private int visits;")
 *         .getter("name")
 *         .setter("name")
 *         .constructor("String name", "this.name = name;")
 *         .method("describe").returns("String").param("String", "prefix")
 *             .body("return prefix + \":\" + name + \":\" + visits;")
 *         .end()
 *         .build("zhuge");
 * }</pre>
 *
 * <p>链式成员：</p>
 * <ul>
 *   <li>{@link #field(String, String)} / {@link #field(String)} — 字段，后者接受
 *   {@code private List<String> tags;} 这类完整声明；</li>
 *   <li>{@link #getter(String)} / {@link #setter(String)} — 按字段类型自动生成访问器，
 *   {@code boolean} 字段生成 {@code isXxx}；</li>
 *   <li>{@link #constructor(String, String)} — 构造器（不声明时自动补无参构造）；</li>
 *   <li>{@link #methodDeclaration(String)} — 原样方法声明；{@link #method(String, String...)} 开启
 *   方法构建器，可继续 {@code returns / param / body}，{@link MethodBuilder#end()} 回到类构建器；</li>
 *   <li>{@link #extendsType(String)} / {@link #implementsType(String)} — 继承与接口；
 *   {@link #importType(String)} 添加 import（字段用简单类名时必填）。</li>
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
     * 字段修饰符（用于从声明里剥出类型）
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
     * 字段声明（已带分号）
     */
    private final List<FieldSpec> fields = new ArrayList<>();

    /**
     * 构造器
     */
    private final List<ConstructorSpec> constructors = new ArrayList<>();

    /**
     * 访问器与方法，按链式调用顺序保存
     */
    private final List<String> members = new ArrayList<>();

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
     * 声明一个字段。
     *
     * @param type 字段类型（可带泛型，如 {@code List<String>}）
     * @param name 字段名
     * @return 当前构建器
     */
    public ScriptBeanBuilder field(String type, String name) {
        return field("private " + requireType(type) + " " + requireName(name) + ";");
    }

    /**
     * 按完整声明添加字段，如 {@code private List<String> tags = new ArrayList<>();}。
     *
     * @param declaration 字段声明（结尾分号可省略）
     * @return 当前构建器
     */
    public ScriptBeanBuilder field(String declaration) {
        FieldSpec spec = FieldSpec.parse(declaration);
        fields.add(spec);
        return this;
    }

    /**
     * 生成字段的 getter，{@code boolean} 字段生成 {@code isXxx}。
     *
     * @param fieldName 已声明字段名
     * @return 当前构建器
     */
    public ScriptBeanBuilder getter(String fieldName) {
        FieldSpec spec = requireField(fieldName);
        String prefix = "boolean".equals(spec.type) ? "is" : "get";
        members.add("    public " + spec.type + " " + prefix + capitalize(spec.name)
                + "() {\n        return " + spec.name + ";\n    }");
        return this;
    }

    /**
     * 生成字段的 setter。
     *
     * @param fieldName 已声明字段名
     * @return 当前构建器
     */
    public ScriptBeanBuilder setter(String fieldName) {
        FieldSpec spec = requireField(fieldName);
        members.add("    public void set" + capitalize(spec.name) + "(" + spec.type + " " + spec.name
                + ") {\n        this." + spec.name + " = " + spec.name + ";\n    }");
        return this;
    }

    /**
     * 生成全部字段的 getter 与 setter。
     *
     * @return 当前构建器
     */
    public ScriptBeanBuilder accessors() {
        for (FieldSpec spec : List.copyOf(fields)) {
            getter(spec.name);
            setter(spec.name);
        }
        return this;
    }

    /**
     * 声明构造器。
     *
     * @param parameters 形参列表源码，如 {@code "String name, int age"}
     * @param body       方法体，允许不带花括号
     * @return 当前构建器
     */
    public ScriptBeanBuilder constructor(String parameters, String body) {
        constructors.add(new ConstructorSpec(parameters == null ? "" : parameters.trim(), wrapBody(body)));
        return this;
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
        members.add("    " + declaration.trim());
        return this;
    }

    /**
     * 开启链式方法构建：继续 {@code returns / param / body / end}。
     *
     * @param name   方法名
     * @param params 形参列表源码，可省略
     * @return 方法构建器
     */
    public MethodBuilder method(String name, String... params) {
        MethodBuilder builder = new MethodBuilder(this, requireName(name));
        for (String param : params) {
            builder.param(param);
        }
        return builder;
    }

    /**
     * 添加 import，如 {@code java.util.List}；重复添加只保留一次。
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
     * 生成完整类源码。
     *
     * @return 可直接编译的类源码
     */
    public String source() {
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
        for (FieldSpec spec : fields) {
            source.append("    ").append(spec.declaration).append("\n");
        }
        if (constructors.isEmpty()) {
            source.append("    public ").append(simpleName).append("() {\n    }\n");
        } else {
            for (ConstructorSpec spec : constructors) {
                source.append("    public ").append(simpleName).append('(').append(spec.parameters)
                        .append(") {\n        ").append(innerBody(spec.body)).append("\n    }\n");
            }
        }
        for (String member : members) {
            source.append(member).append("\n");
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
     * 追加已成型的方法体（供 {@link MethodBuilder#end()} 使用）。
     *
     * @param member 方法源码
     */
    void addMember(String member) {
        members.add(member);
    }

    /**
     * 按字段名查找字段。
     *
     * @param fieldName 字段名
     * @return 字段声明
     */
    private FieldSpec requireField(String fieldName) {
        String name = requireName(fieldName);
        for (FieldSpec spec : fields) {
            if (spec.name.equals(name)) {
                return spec;
            }
        }
        throw new IllegalStateException("未声明字段: " + name + "，请先调用 field(...)");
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
     * 取花括号内部的语句（构造器按行渲染时需要）。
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
     * 解析字段声明：剥出类型与字段名。
     *
     * @param declaration 字段声明
     * @return 字段声明模型
     */
    private record FieldSpec(String declaration, String type, String name) {

        /**
         * 解析字段声明。
         *
         * @param declaration 字段声明（结尾分号可省略）
         * @return 字段声明模型
         */
        static FieldSpec parse(String declaration) {
            String text = declaration == null ? "" : declaration.trim();
            if (text.isEmpty()) {
                throw new IllegalArgumentException("字段声明不能为空");
            }
            if (!text.endsWith(";")) {
                text = text + ";";
            }
            String withoutSemicolon = text.substring(0, text.length() - 1).trim();
            int initializer = withoutSemicolon.indexOf('=');
            String left = initializer < 0 ? withoutSemicolon : withoutSemicolon.substring(0, initializer).trim();
            String[] tokens = left.split("\\s+");
            if (tokens.length < 2) {
                throw new IllegalArgumentException("字段声明至少需要类型与名字: " + declaration);
            }
            String name = tokens[tokens.length - 1];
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
            return new FieldSpec(text.trim(), type.toString(), name);
        }
    }

    /**
     * 构造器声明。
     *
     * @param parameters 形参列表
     * @param body       方法体
     */
    private record ConstructorSpec(String parameters, String body) {
    }

    /**
     * 链式方法构建器：设置返回类型、追加参数、写方法体，{@link #end()} 回到类构建器。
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
         * 方法修饰符
         */
        private String modifiers = "public";

        /**
         * 形参列表
         */
        private final List<String> parameters = new ArrayList<>();

        /**
         * 方法体
         */
        private String body = "";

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
         * 设置方法修饰符，如 {@code "public static"}。
         *
         * @param modifiers 修饰符
         * @return 当前方法构建器
         */
        public MethodBuilder modifier(String modifiers) {
            if (modifiers != null && !modifiers.trim().isEmpty()) {
                this.modifiers = modifiers.trim();
            }
            return this;
        }

        /**
         * 追加一个形参。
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
         * 追加一个形参声明，如 {@code "String who"} 或 {@code "int... ids"}。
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
         * 结束方法构建，把方法加入类构建器。
         *
         * @return 类构建器
         */
        public ScriptBeanBuilder end() {
            owner.addMember("    " + modifiers + " " + returnType + " " + name
                    + "(" + String.join(", ", parameters) + ") " + body);
            return owner;
        }
    }
}