package com.chua.shield.support.pack;

import com.chua.shield.support.crypto.AesGcm;
import com.chua.shield.support.crypto.CryptoSupport;
import com.chua.shield.support.format.ShieldFormat;
import com.chua.shield.support.nativeimage.NativeMethodCompiler;
import com.chua.shield.support.vm.VmMethodCompiler;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 字节码改写：字符串常量加密、入口空指令填充、不透明谓词控制流混淆、调试信息剥离与 VMP 抽取。
 *
 * <p>所有改写都保持方法签名与可验证的栈帧（ClassWriter 使用 COMPUTE_FRAMES + COMPUTE_MAXS，
 * 公共父类解析失败时保守回落 java/lang/Object）。{@code <init>}/{@code <clinit>} 不做控制流与填充改写。</p>
 */
public final class ClassShieldTransformer {

    private static final byte[] STRING_AAD = CryptoSupport.ascii(ShieldFormat.STRING_LABEL);
    private static final String VM_CLASS = "com/chua/shield/support/runtime/ShieldVm";
    private static final String VM_DESC = "(Ljava/lang/String;Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;";
    private static final String NATIVE_CLASS = "com/chua/shield/support/runtime/ShieldNative";
    private static final String NATIVE_DESC = "(Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;";

    private ClassShieldTransformer() {
    }

    public static byte[] transform(byte[] classBytes, TransformSpec spec) {
        if (!spec.obscureStrings() && spec.padding() <= 0 && !spec.controlFlow()
                && !spec.stripDebug() && (spec.vmpMethods() == null || spec.vmpMethods().isEmpty())
                && (spec.nativeMethods() == null || spec.nativeMethods().isEmpty())) {
            return classBytes;
        }
        ClassReader reader = new ClassReader(classBytes);
        if ("module-info".equals(reader.getClassName())) {
            return classBytes;
        }
        ClassNode node = new ClassNode();
        reader.accept(node, spec.stripDebug() ? ClassReader.SKIP_DEBUG : 0);
        if (spec.stripDebug()) {
            node.sourceFile = null;
            node.sourceDebug = null;
        }

        for (MethodNode method : node.methods) {
            if (spec.stripDebug()) {
                method.parameters = null;
                method.localVariables = null;
            }
            boolean hasCode = (method.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) == 0;
            if (!hasCode) {
                continue;
            }
            if (spec.nativeMethods() != null && matchesVmp(spec.nativeMethods(), method.name)) {
                String id = vmId(node.name, method.name, method.desc);
                NativeMethodCompiler.CompiledNative compiled =
                        NativeMethodCompiler.compile(id, node.name, method);
                spec.nativeSources().put(id, compiled.cSource());
                replaceWithNativeStub(method, id);
                continue;
            }
            if (spec.vmpMethods() != null && matchesVmp(spec.vmpMethods(), method.name)
                    && VmMethodCompiler.eligible(method)) {
                byte[] program = VmMethodCompiler.compile(node.name, method);
                if (program != null) {
                    String id = vmId(node.name, method.name, method.desc);
                    spec.vmBlobs().put(id, program);
                    replaceWithVmStub(method, id);
                    continue;
                }
            }
            boolean constructor = "<init>".equals(method.name) || "<clinit>".equals(method.name);
            if (spec.controlFlow() && !constructor && method.instructions.size() > 0) {
                insertOpaquePredicate(method);
            }
            if (spec.padding() > 0 && !constructor) {
                InsnList padding = new InsnList();
                for (int i = 0; i < spec.padding(); i++) {
                    padding.add(new InsnNode(Opcodes.ICONST_0));
                    padding.add(new InsnNode(Opcodes.POP));
                }
                method.instructions.insert(padding);
            }
            if (spec.obscureStrings()) {
                encryptStrings(method, spec.stringKey());
            }
        }

        SafeClassWriter writer = new SafeClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        return writer.toByteArray();
    }

    /**
     * 旧签名入口：仅字符串加密与填充（保留给已有调用方）。
     */
    public static byte[] transform(byte[] classBytes, byte[] stringKey, boolean obscureStrings, int padding) {
        return transform(classBytes, new TransformSpec(stringKey, obscureStrings, false, padding,
                false, Set.of(), new java.util.LinkedHashMap<>(), Set.of(), new java.util.LinkedHashMap<>()));
    }

    private static boolean matchesVmp(Set<String> rules, String methodName) {
        return rules.contains("*") || rules.contains(methodName);
    }

    private static String vmId(String owner, String name, String desc) {
        byte[] digest = CryptoSupport.sha256(CryptoSupport.ascii(owner + "#" + name + desc));
        return CryptoSupport.hex(digest).substring(0, 24);
    }

    private static void encryptStrings(MethodNode method, byte[] stringKey) {
        List<LdcInsnNode> candidates = new ArrayList<>();
        for (AbstractInsnNode instruction = method.instructions.getFirst();
             instruction != null; instruction = instruction.getNext()) {
            if (instruction instanceof LdcInsnNode ldc && ldc.cst instanceof String text && !text.isEmpty()) {
                candidates.add(ldc);
            }
        }
        for (LdcInsnNode ldc : candidates) {
            String text = (String) ldc.cst;
            byte[] sealed = AesGcm.seal(stringKey, text.getBytes(StandardCharsets.UTF_8), STRING_AAD);
            LdcInsnNode replacement = new LdcInsnNode(CryptoSupport.base64(sealed));
            method.instructions.set(ldc, replacement);
            method.instructions.insert(replacement, new MethodInsnNode(Opcodes.INVOKESTATIC,
                    ShieldFormat.STRINGS_CLASS, "reveal", "(Ljava/lang/String;)Ljava/lang/String;", false));
        }
    }

    /**
     * 不透明谓词：{@code ICONST_0; IFEQ cont; <junk>; cont:}。
     *
     * <p>IFEQ 对常量 0 恒跳转，junk 永不执行；但两条路径在字节码层面都合法，
     * 反编译器会看到被污染的跳转与永假分支。</p>
     */
    private static void insertOpaquePredicate(MethodNode method) {
        LabelNode cont = new LabelNode();
        InsnList pre = new InsnList();
        pre.add(new InsnNode(Opcodes.ICONST_0));
        pre.add(new JumpInsnNode(Opcodes.IFEQ, cont));
        pre.add(new InsnNode(Opcodes.ICONST_1));
        pre.add(new InsnNode(Opcodes.POP));
        pre.add(new InsnNode(Opcodes.ACONST_NULL));
        pre.add(new InsnNode(Opcodes.POP));
        pre.add(cont);
        method.instructions.insert(pre);
    }

    /**
     * 把方法体替换为 {@code ShieldVm.invoke(id, receiver, args)} 调用桩。
     */
    private static void replaceWithVmStub(MethodNode method, String id) {
        InsnList code = new InsnList();
        code.add(new LdcInsnNode(id));
        boolean isStatic = (method.access & Opcodes.ACC_STATIC) != 0;
        if (isStatic) {
            code.add(new InsnNode(Opcodes.ACONST_NULL));
        } else {
            code.add(new VarInsnNode(Opcodes.ALOAD, 0));
        }
        Type[] args = Type.getArgumentTypes(method.desc);
        pushInt(code, args.length);
        code.add(new TypeInsnNode(Opcodes.ANEWARRAY, "java/lang/Object"));
        int slot = isStatic ? 0 : 1;
        for (int i = 0; i < args.length; i++) {
            code.add(new InsnNode(Opcodes.DUP));
            pushInt(code, i);
            loadAndBox(code, args[i], slot);
            code.add(new InsnNode(Opcodes.AASTORE));
            slot += args[i].getSize();
        }
        code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, VM_CLASS, "invoke", VM_DESC, false));
        Type ret = Type.getReturnType(method.desc);
        switch (ret.getSort()) {
            case Type.VOID -> {
                code.add(new InsnNode(Opcodes.POP));
                code.add(new InsnNode(Opcodes.RETURN));
            }
            case Type.BOOLEAN, Type.BYTE, Type.CHAR, Type.SHORT, Type.INT -> {
                code.add(new TypeInsnNode(Opcodes.CHECKCAST, "java/lang/Number"));
                code.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/Number", "intValue", "()I", false));
                code.add(new InsnNode(Opcodes.IRETURN));
            }
            case Type.LONG -> {
                code.add(new TypeInsnNode(Opcodes.CHECKCAST, "java/lang/Number"));
                code.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/Number", "longValue", "()J", false));
                code.add(new InsnNode(Opcodes.LRETURN));
            }
            case Type.FLOAT -> {
                code.add(new TypeInsnNode(Opcodes.CHECKCAST, "java/lang/Number"));
                code.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/Number", "floatValue", "()F", false));
                code.add(new InsnNode(Opcodes.FRETURN));
            }
            case Type.DOUBLE -> {
                code.add(new TypeInsnNode(Opcodes.CHECKCAST, "java/lang/Number"));
                code.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/Number", "doubleValue", "()D", false));
                code.add(new InsnNode(Opcodes.DRETURN));
            }
            default -> {
                String cast = ret.getSort() == Type.ARRAY ? ret.getDescriptor() : ret.getInternalName();
                code.add(new TypeInsnNode(Opcodes.CHECKCAST, cast));
                code.add(new InsnNode(Opcodes.ARETURN));
            }
        }
        method.instructions = code;
        method.tryCatchBlocks = new ArrayList<>();
        method.localVariables = null;
        method.maxStack = 0;
        method.maxLocals = 0;
    }

    /**
     * 把静态方法体替换为 {@code ShieldNative.invoke(id, desc, args)} 原生调用桩。
     */
    private static void replaceWithNativeStub(MethodNode method, String id) {
        InsnList code = new InsnList();
        code.add(new LdcInsnNode(id));
        code.add(new LdcInsnNode(method.desc));
        Type[] args = Type.getArgumentTypes(method.desc);
        pushInt(code, args.length);
        code.add(new TypeInsnNode(Opcodes.ANEWARRAY, "java/lang/Object"));
        int slot = 0;
        for (int i = 0; i < args.length; i++) {
            code.add(new InsnNode(Opcodes.DUP));
            pushInt(code, i);
            loadAndBox(code, args[i], slot);
            code.add(new InsnNode(Opcodes.AASTORE));
            slot += args[i].getSize();
        }
        code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, NATIVE_CLASS, "invoke", NATIVE_DESC, false));
        Type ret = Type.getReturnType(method.desc);
        switch (ret.getSort()) {
            case Type.VOID -> {
                code.add(new InsnNode(Opcodes.POP));
                code.add(new InsnNode(Opcodes.RETURN));
            }
            case Type.BOOLEAN, Type.BYTE, Type.CHAR, Type.SHORT, Type.INT -> {
                code.add(new TypeInsnNode(Opcodes.CHECKCAST, "java/lang/Number"));
                code.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/Number", "intValue", "()I", false));
                code.add(new InsnNode(Opcodes.IRETURN));
            }
            case Type.LONG -> {
                code.add(new TypeInsnNode(Opcodes.CHECKCAST, "java/lang/Number"));
                code.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/Number", "longValue", "()J", false));
                code.add(new InsnNode(Opcodes.LRETURN));
            }
            default -> throw new com.chua.shield.support.ShieldException(
                    "原生方法暂不支持返回类型：" + ret.getClassName());
        }
        method.instructions = code;
        method.tryCatchBlocks = new ArrayList<>();
        method.localVariables = null;
        method.maxStack = 0;
        method.maxLocals = 0;
    }

    private static void loadAndBox(InsnList code, Type type, int slot) {
        switch (type.getSort()) {
            case Type.BOOLEAN, Type.BYTE, Type.CHAR, Type.SHORT, Type.INT -> {
                code.add(new VarInsnNode(Opcodes.ILOAD, slot));
                code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/Integer", "valueOf",
                        "(I)Ljava/lang/Integer;", false));
            }
            case Type.LONG -> {
                code.add(new VarInsnNode(Opcodes.LLOAD, slot));
                code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/Long", "valueOf",
                        "(J)Ljava/lang/Long;", false));
            }
            case Type.FLOAT -> {
                code.add(new VarInsnNode(Opcodes.FLOAD, slot));
                code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/Float", "valueOf",
                        "(F)Ljava/lang/Float;", false));
            }
            case Type.DOUBLE -> {
                code.add(new VarInsnNode(Opcodes.DLOAD, slot));
                code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/Double", "valueOf",
                        "(D)Ljava/lang/Double;", false));
            }
            default -> code.add(new VarInsnNode(Opcodes.ALOAD, slot));
        }
    }

    private static void pushInt(InsnList code, int value) {
        if (value >= -1 && value <= 5) {
            code.add(new InsnNode(Opcodes.ICONST_0 + value));
        } else if (value >= Byte.MIN_VALUE && value <= Byte.MAX_VALUE) {
            code.add(new org.objectweb.asm.tree.IntInsnNode(Opcodes.BIPUSH, value));
        } else {
            code.add(new org.objectweb.asm.tree.IntInsnNode(Opcodes.SIPUSH, value));
        }
    }

    /**
     * 帧计算时对类路径里找不到的应用类保守回落 Object，避免打包机必须能加载被保护类。
     */
    private static final class SafeClassWriter extends ClassWriter {

        private SafeClassWriter(int flags) {
            super(flags);
        }

        @Override
        protected String getCommonSuperClass(String type1, String type2) {
            try {
                return super.getCommonSuperClass(type1, type2);
            } catch (Throwable ignored) {
                return "java/lang/Object";
            }
        }
    }
}
