package com.chua.shield.support.pack;

import com.chua.shield.support.ShieldException;
import com.chua.shield.support.crypto.AesGcm;
import com.chua.shield.support.crypto.CryptoSupport;
import com.chua.shield.support.format.ShieldFormat;
import com.chua.shield.support.vm.VmMethodCompiler;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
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
 * 字节码改写：字符串常量加密、数字常量混淆、static final 常量迁入 &lt;clinit&gt;、
 * 入口/返回前不透明谓词控制流混淆、入口空指令填充、调试信息剥离与 VMP 抽取。
 *
 * <p>所有改写都保持方法签名与可验证的栈帧（ClassWriter 使用 COMPUTE_FRAMES + COMPUTE_MAXS，
 * 公共父类解析失败时保守回落 java/lang/Object）。{@code <init>}/{@code <clinit>} 不做控制流与填充改写。</p>
 */
public final class ClassShieldTransformer {

    private static final byte[] STRING_AAD = CryptoSupport.ascii(ShieldFormat.STRING_LABEL);
    private static final String VM_CLASS = "com/chua/shield/support/runtime/ShieldVm";
    private static final String VM_DESC = "(Ljava/lang/String;Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;";
    private static final String NUMBERS_CLASS = "com/chua/shield/support/runtime/ShieldNumbers";

    private ClassShieldTransformer() {
    }

    public static byte[] transform(byte[] classBytes, TransformSpec spec) {
        if (!spec.obscureStrings() && !spec.obscureNumbers() && spec.padding() <= 0 && !spec.controlFlow()
                && !spec.stripDebug() && !spec.vmpAll()
                && (spec.vmpMethods() == null || spec.vmpMethods().isEmpty())) {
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

        moveConstantFieldsToClinit(node, spec);

        for (MethodNode method : node.methods) {
            if (spec.stripDebug()) {
                method.parameters = null;
                method.localVariables = null;
            }
            boolean hasCode = (method.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) == 0;
            if (!hasCode) {
                continue;
            }
            if (VmMethodCompiler.eligible(method)) {
                boolean explicitVmp = spec.vmpMethods() != null && matchesVmp(spec.vmpMethods(), method.name);
                byte[] program = null;
                if (explicitVmp) {
                    program = VmMethodCompiler.compile(node.name, method);
                } else if (spec.vmpAll()) {
                    try {
                        program = VmMethodCompiler.compile(node.name, method);
                    } catch (RuntimeException ignored) {
                        // --vmp-all 模式下跳过不支持的指令（invokedynamic 等），保留在 class 中由类加密保护
                        program = null;
                    }
                }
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
            if (spec.obscureNumbers() && spec.numberKey() != null) {
                obscureNumbers(method, spec.numberKey());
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
        return transform(classBytes, new TransformSpec(stringKey, null, obscureStrings, false,
                false, padding, false, Set.of(), false, new java.util.LinkedHashMap<>()));
    }

    /**
     * 把 static final 字符串/整型常量字段的 ConstantValue 迁移到 &lt;clinit&gt;：
     * 原 ConstantValue 属性在 class 文件里是明文，迁走后由后续的字符串/数字混淆流程改写。
     */
    private static void moveConstantFieldsToClinit(ClassNode node, TransformSpec spec) {
        List<FieldNode> moved = new ArrayList<>();
        for (FieldNode field : node.fields) {
            if ((field.access & Opcodes.ACC_STATIC) == 0 || field.value == null) {
                continue;
            }
            boolean moveString = spec.obscureStrings() && field.value instanceof String s && !s.isEmpty();
            boolean moveNumber = spec.obscureNumbers() && spec.numberKey() != null
                    && (field.value instanceof Integer || field.value instanceof Long);
            if (moveString || moveNumber) {
                moved.add(field);
            }
        }
        if (moved.isEmpty()) {
            return;
        }
        MethodNode clinit = null;
        for (MethodNode method : node.methods) {
            if ("<clinit>".equals(method.name)) {
                clinit = method;
                break;
            }
        }
        if (clinit == null) {
            clinit = new MethodNode(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
            clinit.instructions.add(new InsnNode(Opcodes.RETURN));
            node.methods.add(0, clinit);
        }
        InsnList init = new InsnList();
        for (FieldNode field : moved) {
            init.add(new LdcInsnNode(field.value));
            init.add(new FieldInsnNode(Opcodes.PUTSTATIC, node.name, field.name, field.desc));
            field.value = null;
        }
        clinit.instructions.insert(init);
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
     * 数字常量混淆：把 BIPUSH/SIPUSH/LDC(int|long)/LCONST 替换为
     * {@code LDC "base64(xor加密后的值)"; INVOKESTATIC ShieldNumbers.revealInt/revealLong}。
     */
    private static void obscureNumbers(MethodNode method, byte[] numberKey) {
        int intMask = ((numberKey[0] & 0xFF) << 24) | ((numberKey[1] & 0xFF) << 16)
                | ((numberKey[2] & 0xFF) << 8) | (numberKey[3] & 0xFF);
        long longMask = 0L;
        for (int i = 0; i < 8; i++) {
            longMask = (longMask << 8) | (numberKey[i] & 0xFFL);
        }
        List<AbstractInsnNode> candidates = new ArrayList<>();
        for (AbstractInsnNode instruction = method.instructions.getFirst();
             instruction != null; instruction = instruction.getNext()) {
            candidates.add(instruction);
        }
        for (AbstractInsnNode instruction : candidates) {
            int opcode = instruction.getOpcode();
            if (instruction instanceof IntInsnNode intInsn
                    && (opcode == Opcodes.BIPUSH || opcode == Opcodes.SIPUSH)) {
                String token = intToken(intInsn.operand ^ intMask);
                LdcInsnNode ldc = new LdcInsnNode(token);
                method.instructions.set(instruction, ldc);
                method.instructions.insert(ldc, new MethodInsnNode(Opcodes.INVOKESTATIC,
                        NUMBERS_CLASS, "revealInt", "(Ljava/lang/String;)I", false));
            } else if (instruction instanceof LdcInsnNode ldc && ldc.cst instanceof Integer value) {
                String token = intToken(value ^ intMask);
                LdcInsnNode replacement = new LdcInsnNode(token);
                method.instructions.set(ldc, replacement);
                method.instructions.insert(replacement, new MethodInsnNode(Opcodes.INVOKESTATIC,
                        NUMBERS_CLASS, "revealInt", "(Ljava/lang/String;)I", false));
            } else if (instruction instanceof LdcInsnNode ldc && ldc.cst instanceof Long value) {
                String token = longToken(value ^ longMask);
                LdcInsnNode replacement = new LdcInsnNode(token);
                method.instructions.set(ldc, replacement);
                method.instructions.insert(replacement, new MethodInsnNode(Opcodes.INVOKESTATIC,
                        NUMBERS_CLASS, "revealLong", "(Ljava/lang/String;)J", false));
            } else if (instruction instanceof InsnNode
                    && (opcode == Opcodes.LCONST_0 || opcode == Opcodes.LCONST_1)) {
                long value = opcode == Opcodes.LCONST_0 ? 0L : 1L;
                String token = longToken(value ^ longMask);
                LdcInsnNode replacement = new LdcInsnNode(token);
                method.instructions.set(instruction, replacement);
                method.instructions.insert(replacement, new MethodInsnNode(Opcodes.INVOKESTATIC,
                        NUMBERS_CLASS, "revealLong", "(Ljava/lang/String;)J", false));
            }
        }
    }

    private static String intToken(int encoded) {
        return CryptoSupport.base64(new byte[]{
                (byte) (encoded >>> 24), (byte) (encoded >>> 16), (byte) (encoded >>> 8), (byte) encoded});
    }

    private static String longToken(long encoded) {
        byte[] raw = new byte[8];
        for (int i = 7; i >= 0; i--) {
            raw[i] = (byte) encoded;
            encoded >>>= 8;
        }
        return CryptoSupport.base64(raw);
    }

    /**
     * 不透明谓词：{@code ICONST_0; IFEQ cont; <junk>; cont:}。
     *
     * <p>方法入口插入一次，并在每个 return 前再插入一次，污染控制流图。</p>
     */
    private static void insertOpaquePredicate(MethodNode method) {
        method.instructions.insert(opaquePredicate());
        insertReturnOpaquePredicates(method);
    }

    private static InsnList opaquePredicate() {
        LabelNode cont = new LabelNode();
        InsnList pre = new InsnList();
        pre.add(new InsnNode(Opcodes.ICONST_0));
        pre.add(new JumpInsnNode(Opcodes.IFEQ, cont));
        pre.add(new InsnNode(Opcodes.ICONST_1));
        pre.add(new InsnNode(Opcodes.POP));
        pre.add(new InsnNode(Opcodes.ACONST_NULL));
        pre.add(new InsnNode(Opcodes.POP));
        pre.add(cont);
        return pre;
    }

    private static void insertReturnOpaquePredicates(MethodNode method) {
        List<AbstractInsnNode> returns = new ArrayList<>();
        for (AbstractInsnNode instruction = method.instructions.getFirst();
             instruction != null; instruction = instruction.getNext()) {
            int opcode = instruction.getOpcode();
            if (opcode >= Opcodes.IRETURN && opcode <= Opcodes.RETURN) {
                returns.add(instruction);
            }
        }
        for (AbstractInsnNode returnNode : returns) {
            method.instructions.insertBefore(returnNode, opaquePredicate());
        }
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
            code.add(new IntInsnNode(Opcodes.BIPUSH, value));
        } else {
            code.add(new IntInsnNode(Opcodes.SIPUSH, value));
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
