package com.chua.shield.support.runtime;

import com.chua.shield.support.ShieldException;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * VMP 解释器：执行 {@code VmMethodCompiler} 生成的自定义指令流（运行时零 ASM 依赖）。
 *
 * <p>被虚拟化的方法在 class 中只剩一个调用桩：
 * {@code ShieldVm.invoke(vmId, receiver, args)}。指令流作为加密资源存放在
 * {@code META-INF/shield/vm/<id>.bin}，首次调用时由类加载器解密、解析并缓存。</p>
 */
public final class ShieldVm {

    private static final String VM_PREFIX = "META-INF/shield/vm/";
    private static final Map<String, Program> PROGRAMS = new ConcurrentHashMap<>();

    private ShieldVm() {
    }

    /**
     * 虚拟化方法入口。
     */
    public static Object invoke(String id, Object receiver, Object[] args) {
        Program program = PROGRAMS.get(id);
        if (program == null) {
            program = PROGRAMS.computeIfAbsent(id, ShieldVm::load);
        }
        return program.execute(receiver, args == null ? new Object[0] : args);
    }

    private static Program load(String id) {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) {
            loader = ShieldVm.class.getClassLoader();
        }
        try (var in = loader.getResourceAsStream(VM_PREFIX + id + ".bin")) {
            if (in == null) {
                throw new ShieldException("VM 程序不存在：" + id);
            }
            return Program.parse(in.readAllBytes());
        } catch (IOException e) {
            throw new ShieldException("读取 VM 程序失败：" + id, e);
        }
    }

    /** 未初始化对象占位符：NEW 时入栈，构造器执行后回填真实实例。 */
    private static final class VmObject {
        Object value;
    }

    private record MemberRef(int opcode, String owner, String name, String desc) {
    }

    private record TypeRef(String desc) {
    }

    private static final class Program {
        private final String desc;
        private final boolean isStatic;
        private final Object[] pool;
        private final int[] op;
        private final int[] a;
        private final int[] b;
        private final Object[] extra;
        private final Handler[] handlers;
        private final int maxLocals;

        private Program(String desc, boolean isStatic, Object[] pool,
                        int[] op, int[] a, int[] b, Object[] extra, Handler[] handlers, int maxLocals) {
            this.desc = desc;
            this.isStatic = isStatic;
            this.pool = pool;
            this.op = op;
            this.a = a;
            this.b = b;
            this.extra = extra;
            this.handlers = handlers;
            this.maxLocals = maxLocals;
        }

        private record Handler(int start, int end, int target, String type) {
        }

        static Program parse(byte[] data) {
            try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
                byte[] magic = in.readNBytes(4);
                if (magic.length != 4 || magic[0] != 'C' || magic[1] != 'V' || magic[2] != 'M' || magic[3] != '2') {
                    throw new ShieldException("VM 程序格式非法");
                }
                String desc = in.readUTF();
                boolean isStatic = in.readBoolean();
                int poolSize = in.readInt();
                Object[] pool = new Object[poolSize];
                for (int i = 0; i < poolSize; i++) {
                    int tag = in.readUnsignedByte();
                    switch (tag) {
                        case 1 -> pool[i] = in.readUTF();
                        case 2 -> pool[i] = in.readInt();
                        case 3 -> pool[i] = in.readLong();
                        case 4 -> pool[i] = in.readFloat();
                        case 5 -> pool[i] = in.readDouble();
                        case 6 -> pool[i] = new MemberRef(in.readInt(), in.readUTF(), in.readUTF(), in.readUTF());
                        case 7 -> pool[i] = new TypeRef(in.readUTF());
                        default -> throw new ShieldException("VM 常量池标签非法：" + tag);
                    }
                }
                int handlerCount = in.readInt();
                Handler[] handlers = new Handler[handlerCount];
                for (int h = 0; h < handlerCount; h++) {
                    handlers[h] = new Handler(in.readInt(), in.readInt(), in.readInt(), in.readUTF());
                }
                int count = in.readInt();
                int[] op = new int[count];
                int[] a = new int[count];
                int[] b = new int[count];
                Object[] extra = new Object[count];
                int maxVar = -1;
                for (int i = 0; i < count; i++) {
                    int code = in.readUnsignedByte();
                    op[i] = code;
                    switch (code) {
                        case VmOps.ILOAD, VmOps.LLOAD, VmOps.FLOAD, VmOps.DLOAD, VmOps.ALOAD,
                                VmOps.ISTORE, VmOps.LSTORE, VmOps.FSTORE, VmOps.DSTORE, VmOps.ASTORE -> {
                            a[i] = in.readInt();
                            maxVar = Math.max(maxVar, a[i]);
                        }
                        case VmOps.IINC -> {
                            a[i] = in.readInt();
                            b[i] = in.readInt();
                            maxVar = Math.max(maxVar, a[i]);
                        }
                        case VmOps.BIPUSH, VmOps.SIPUSH, VmOps.NEWARRAY, VmOps.LDC -> a[i] = in.readInt();
                        case VmOps.GETSTATIC, VmOps.PUTSTATIC, VmOps.GETFIELD, VmOps.PUTFIELD,
                                VmOps.INVOKEVIRTUAL, VmOps.INVOKESPECIAL, VmOps.INVOKESTATIC,
                                VmOps.INVOKEINTERFACE, VmOps.NEW, VmOps.ANEWARRAY,
                                VmOps.CHECKCAST, VmOps.INSTANCEOF -> a[i] = in.readInt();
                        case VmOps.IFEQ, VmOps.IFNE, VmOps.IFLT, VmOps.IFGE, VmOps.IFGT, VmOps.IFLE,
                                VmOps.IF_ICMPEQ, VmOps.IF_ICMPNE, VmOps.IF_ICMPLT, VmOps.IF_ICMPGE,
                                VmOps.IF_ICMPGT, VmOps.IF_ICMPLE, VmOps.IF_ACMPEQ, VmOps.IF_ACMPNE,
                                VmOps.GOTO, VmOps.IFNULL, VmOps.IFNONNULL -> a[i] = in.readInt();
                        case VmOps.TABLESWITCH -> {
                            a[i] = in.readInt();
                            b[i] = in.readInt();
                            int def = in.readInt();
                            int[] targets = new int[b[i] - a[i] + 2];
                            targets[0] = def;
                            for (int j = 1; j < targets.length; j++) {
                                targets[j] = in.readInt();
                            }
                            extra[i] = targets;
                        }
                        case VmOps.LOOKUPSWITCH -> {
                            int def = in.readInt();
                            int n = in.readInt();
                            int[] targets = new int[n * 2 + 1];
                            targets[0] = def;
                            for (int j = 0; j < n; j++) {
                                targets[j * 2 + 1] = in.readInt();
                                targets[j * 2 + 2] = in.readInt();
                            }
                            extra[i] = targets;
                        }
                        default -> {
                            // 无操作数
                        }
                    }
                }
                int slots = maxVar + 1;
                int argSlots = isStatic ? 0 : 1;
                for (String arg : argDescriptors(desc)) {
                    argSlots += descSize(arg);
                }
                return new Program(desc, isStatic, pool, op, a, b, extra, handlers,
                        Math.max(slots, argSlots) + 2);
            } catch (IOException e) {
                throw new ShieldException("解析 VM 程序失败", e);
            }
        }

        Object execute(Object receiver, Object[] args) {
            Object[] locals = new Object[maxLocals];
            int slot = 0;
            if (!isStatic) {
                locals[slot++] = receiver;
            }
            List<String> argDescs = argDescriptors(desc);
            for (int i = 0; i < argDescs.size(); i++) {
                String argDesc = argDescs.get(i);
                locals[slot] = coerce(args[i], argDesc);
                slot += descSize(argDesc);
            }
            Object[] stack = new Object[64];
            int sp = 0;
            int pc = 0;
            while (true) {
                int current = pc;
                int code = op[current];
                pc = current + 1;
                try {
                switch (code) {
                    case VmOps.NOP -> {
                    }
                    case VmOps.ACONST_NULL -> stack[sp++] = null;
                    case VmOps.ICONST_M1 -> stack[sp++] = -1;
                    case VmOps.ICONST_0 -> stack[sp++] = 0;
                    case VmOps.ICONST_1 -> stack[sp++] = 1;
                    case VmOps.ICONST_2 -> stack[sp++] = 2;
                    case VmOps.ICONST_3 -> stack[sp++] = 3;
                    case VmOps.ICONST_4 -> stack[sp++] = 4;
                    case VmOps.ICONST_5 -> stack[sp++] = 5;
                    case VmOps.LCONST_0 -> stack[sp++] = 0L;
                    case VmOps.LCONST_1 -> stack[sp++] = 1L;
                    case VmOps.FCONST_0 -> stack[sp++] = 0f;
                    case VmOps.FCONST_1 -> stack[sp++] = 1f;
                    case VmOps.FCONST_2 -> stack[sp++] = 2f;
                    case VmOps.DCONST_0 -> stack[sp++] = 0d;
                    case VmOps.DCONST_1 -> stack[sp++] = 1d;
                    case VmOps.BIPUSH, VmOps.SIPUSH -> stack[sp++] = a[current];
                    case VmOps.LDC -> {
                        Object value = pool[a[current]];
                        if (value instanceof TypeRef typeRef) {
                            stack[sp++] = typeToClass(typeRef.desc());
                        } else if (value instanceof MemberRef) {
                            throw new ShieldException("VM 不支持 LDC 成员常量");
                        } else {
                            stack[sp++] = value;
                        }
                    }
                    case VmOps.ILOAD, VmOps.LLOAD, VmOps.FLOAD, VmOps.DLOAD, VmOps.ALOAD ->
                            stack[sp++] = locals[a[current]];
                    case VmOps.ISTORE, VmOps.LSTORE, VmOps.FSTORE, VmOps.DSTORE, VmOps.ASTORE ->
                            locals[a[current]] = stack[--sp];
                    case VmOps.IALOAD, VmOps.LALOAD, VmOps.FALOAD, VmOps.DALOAD, VmOps.AALOAD,
                            VmOps.BALOAD, VmOps.CALOAD, VmOps.SALOAD -> {
                        int idx = popInt(stack, --sp);
                        Object arr = unwrap(stack[--sp]);
                        stack[sp++] = arrayGet(arr, idx, code);
                    }
                    case VmOps.IASTORE, VmOps.LASTORE, VmOps.FASTORE, VmOps.DASTORE, VmOps.AASTORE,
                            VmOps.BASTORE, VmOps.CASTORE, VmOps.SASTORE -> {
                        Object value = unwrap(stack[--sp]);
                        int idx = ((Number) stack[--sp]).intValue();
                        Object arr = unwrap(stack[--sp]);
                        arraySet(arr, idx, value, code);
                    }
                    case VmOps.POP -> sp--;
                    case VmOps.POP2 -> sp -= isCat2(stack[sp - 1]) ? 1 : 2;
                    case VmOps.DUP -> {
                        stack[sp] = stack[sp - 1];
                        sp++;
                    }
                    case VmOps.DUP_X1 -> {
                        Object v1 = stack[--sp];
                        Object v2 = stack[--sp];
                        stack[sp++] = v1;
                        stack[sp++] = v2;
                        stack[sp++] = v1;
                    }
                    case VmOps.DUP_X2 -> {
                        Object v1 = stack[--sp];
                        if (isCat2(v1)) {
                            Object v2 = stack[--sp];
                            stack[sp++] = v1;
                            stack[sp++] = v2;
                            stack[sp++] = v1;
                        } else {
                            Object v2 = stack[--sp];
                            Object v3 = stack[--sp];
                            stack[sp++] = v1;
                            stack[sp++] = v3;
                            stack[sp++] = v2;
                            stack[sp++] = v1;
                        }
                    }
                    case VmOps.DUP2 -> {
                        if (isCat2(stack[sp - 1])) {
                            stack[sp] = stack[sp - 1];
                            sp++;
                        } else {
                            stack[sp] = stack[sp - 2];
                            stack[sp + 1] = stack[sp - 1];
                            sp += 2;
                        }
                    }
                    case VmOps.DUP2_X1 -> {
                        if (isCat2(stack[sp - 1])) {
                            Object v1 = stack[--sp];
                            Object v2 = stack[--sp];
                            stack[sp++] = v1;
                            stack[sp++] = v2;
                            stack[sp++] = v1;
                        } else {
                            Object v1 = stack[--sp];
                            Object v2 = stack[--sp];
                            Object v3 = stack[--sp];
                            stack[sp++] = v2;
                            stack[sp++] = v1;
                            stack[sp++] = v3;
                            stack[sp++] = v2;
                            stack[sp++] = v1;
                        }
                    }
                    case VmOps.DUP2_X2 -> {
                        if (isCat2(stack[sp - 1])) {
                            Object v1 = stack[--sp];
                            if (isCat2(stack[sp - 1])) {
                                Object v2 = stack[--sp];
                                stack[sp++] = v1;
                                stack[sp++] = v2;
                                stack[sp++] = v1;
                            } else {
                                Object v2 = stack[--sp];
                                Object v3 = stack[--sp];
                                stack[sp++] = v1;
                                stack[sp++] = v3;
                                stack[sp++] = v2;
                                stack[sp++] = v1;
                            }
                        } else {
                            Object v1 = stack[--sp];
                            Object v2 = stack[--sp];
                            if (isCat2(stack[sp - 1])) {
                                Object v3 = stack[--sp];
                                stack[sp++] = v2;
                                stack[sp++] = v1;
                                stack[sp++] = v3;
                                stack[sp++] = v2;
                                stack[sp++] = v1;
                            } else {
                                Object v3 = stack[--sp];
                                Object v4 = stack[--sp];
                                stack[sp++] = v2;
                                stack[sp++] = v1;
                                stack[sp++] = v4;
                                stack[sp++] = v3;
                                stack[sp++] = v2;
                                stack[sp++] = v1;
                            }
                        }
                    }
                    case VmOps.SWAP -> {
                        Object v1 = stack[--sp];
                        Object v2 = stack[--sp];
                        stack[sp++] = v1;
                        stack[sp++] = v2;
                    }
                    case VmOps.IADD -> {
                        int v2 = popInt(stack, --sp);
                        int v1 = popInt(stack, --sp);
                        stack[sp++] = v1 + v2;
                    }
                    case VmOps.ISUB -> {
                        int v2 = popInt(stack, --sp);
                        int v1 = popInt(stack, --sp);
                        stack[sp++] = v1 - v2;
                    }
                    case VmOps.IMUL -> {
                        int v2 = popInt(stack, --sp);
                        int v1 = popInt(stack, --sp);
                        stack[sp++] = v1 * v2;
                    }
                    case VmOps.IDIV -> {
                        int v2 = popInt(stack, --sp);
                        int v1 = popInt(stack, --sp);
                        stack[sp++] = v1 / v2;
                    }
                    case VmOps.IREM -> {
                        int v2 = popInt(stack, --sp);
                        int v1 = popInt(stack, --sp);
                        stack[sp++] = v1 % v2;
                    }
                    case VmOps.INEG -> stack[sp - 1] = -((Number) stack[sp - 1]).intValue();
                    case VmOps.ISHL -> {
                        int v2 = popInt(stack, --sp);
                        int v1 = popInt(stack, --sp);
                        stack[sp++] = v1 << (v2 & 31);
                    }
                    case VmOps.ISHR -> {
                        int v2 = popInt(stack, --sp);
                        int v1 = popInt(stack, --sp);
                        stack[sp++] = v1 >> (v2 & 31);
                    }
                    case VmOps.IUSHR -> {
                        int v2 = popInt(stack, --sp);
                        int v1 = popInt(stack, --sp);
                        stack[sp++] = v1 >>> (v2 & 31);
                    }
                    case VmOps.IAND -> {
                        int v2 = popInt(stack, --sp);
                        int v1 = popInt(stack, --sp);
                        stack[sp++] = v1 & v2;
                    }
                    case VmOps.IOR -> {
                        int v2 = popInt(stack, --sp);
                        int v1 = popInt(stack, --sp);
                        stack[sp++] = v1 | v2;
                    }
                    case VmOps.IXOR -> {
                        int v2 = popInt(stack, --sp);
                        int v1 = popInt(stack, --sp);
                        stack[sp++] = v1 ^ v2;
                    }
                    case VmOps.LADD, VmOps.LSUB, VmOps.LMUL, VmOps.LDIV, VmOps.LREM,
                            VmOps.LAND, VmOps.LOR, VmOps.LXOR -> {
                        long v2 = popLong(stack, --sp);
                        long v1 = popLong(stack, --sp);
                        stack[sp++] = switch (code) {
                            case VmOps.LADD -> v1 + v2;
                            case VmOps.LSUB -> v1 - v2;
                            case VmOps.LMUL -> v1 * v2;
                            case VmOps.LDIV -> v1 / v2;
                            case VmOps.LREM -> v1 % v2;
                            case VmOps.LAND -> v1 & v2;
                            case VmOps.LOR -> v1 | v2;
                            default -> v1 ^ v2;
                        };
                    }
                    case VmOps.LSHL, VmOps.LSHR, VmOps.LUSHR -> {
                        int v2 = popInt(stack, --sp);
                        long v1 = popLong(stack, --sp);
                        stack[sp++] = switch (code) {
                            case VmOps.LSHL -> v1 << (v2 & 63);
                            case VmOps.LSHR -> v1 >> (v2 & 63);
                            default -> v1 >>> (v2 & 63);
                        };
                    }
                    case VmOps.LNEG -> stack[sp - 1] = -((Number) stack[sp - 1]).longValue();
                    case VmOps.FADD, VmOps.FSUB, VmOps.FMUL, VmOps.FDIV, VmOps.FREM -> {
                        float v2 = popFloat(stack, --sp);
                        float v1 = popFloat(stack, --sp);
                        stack[sp++] = switch (code) {
                            case VmOps.FADD -> v1 + v2;
                            case VmOps.FSUB -> v1 - v2;
                            case VmOps.FMUL -> v1 * v2;
                            case VmOps.FDIV -> v1 / v2;
                            default -> v1 % v2;
                        };
                    }
                    case VmOps.FNEG -> stack[sp - 1] = -((Number) stack[sp - 1]).floatValue();
                    case VmOps.DADD, VmOps.DSUB, VmOps.DMUL, VmOps.DDIV, VmOps.DREM -> {
                        double v2 = popDouble(stack, --sp);
                        double v1 = popDouble(stack, --sp);
                        stack[sp++] = switch (code) {
                            case VmOps.DADD -> v1 + v2;
                            case VmOps.DSUB -> v1 - v2;
                            case VmOps.DMUL -> v1 * v2;
                            case VmOps.DDIV -> v1 / v2;
                            default -> v1 % v2;
                        };
                    }
                    case VmOps.DNEG -> stack[sp - 1] = -((Number) stack[sp - 1]).doubleValue();
                    case VmOps.IINC -> locals[a[current]] = ((Number) locals[a[current]]).intValue() + b[current];
                    case VmOps.I2L -> stack[sp - 1] = ((Number) stack[sp - 1]).longValue();
                    case VmOps.I2F -> stack[sp - 1] = ((Number) stack[sp - 1]).floatValue();
                    case VmOps.I2D -> stack[sp - 1] = ((Number) stack[sp - 1]).doubleValue();
                    case VmOps.L2I -> stack[sp - 1] = ((Number) stack[sp - 1]).intValue();
                    case VmOps.L2F -> stack[sp - 1] = ((Number) stack[sp - 1]).floatValue();
                    case VmOps.L2D -> stack[sp - 1] = ((Number) stack[sp - 1]).doubleValue();
                    case VmOps.F2I -> stack[sp - 1] = ((Number) stack[sp - 1]).intValue();
                    case VmOps.F2L -> stack[sp - 1] = ((Number) stack[sp - 1]).longValue();
                    case VmOps.F2D -> stack[sp - 1] = ((Number) stack[sp - 1]).doubleValue();
                    case VmOps.D2I -> stack[sp - 1] = ((Number) stack[sp - 1]).intValue();
                    case VmOps.D2L -> stack[sp - 1] = ((Number) stack[sp - 1]).longValue();
                    case VmOps.D2F -> stack[sp - 1] = ((Number) stack[sp - 1]).floatValue();
                    case VmOps.I2B -> stack[sp - 1] = (int) ((byte) ((Number) stack[sp - 1]).intValue());
                    case VmOps.I2C -> stack[sp - 1] = (int) ((char) ((Number) stack[sp - 1]).intValue());
                    case VmOps.I2S -> stack[sp - 1] = (int) ((short) ((Number) stack[sp - 1]).intValue());
                    case VmOps.LCMP -> {
                        long v2 = popLong(stack, --sp);
                        long v1 = popLong(stack, --sp);
                        stack[sp++] = Long.compare(v1, v2);
                    }
                    case VmOps.FCMPL, VmOps.FCMPG -> {
                        float v2 = popFloat(stack, --sp);
                        float v1 = popFloat(stack, --sp);
                        int cmp;
                        if (Float.isNaN(v1) || Float.isNaN(v2)) {
                            cmp = code == VmOps.FCMPL ? -1 : 1;
                        } else if (v1 == v2) {
                            cmp = 0;
                        } else {
                            cmp = v1 < v2 ? -1 : 1;
                        }
                        stack[sp++] = cmp;
                    }
                    case VmOps.DCMPL, VmOps.DCMPG -> {
                        double v2 = popDouble(stack, --sp);
                        double v1 = popDouble(stack, --sp);
                        int cmp;
                        if (Double.isNaN(v1) || Double.isNaN(v2)) {
                            cmp = code == VmOps.DCMPL ? -1 : 1;
                        } else if (v1 == v2) {
                            cmp = 0;
                        } else {
                            cmp = v1 < v2 ? -1 : 1;
                        }
                        stack[sp++] = cmp;
                    }
                    case VmOps.IFEQ -> pc = popInt(stack, --sp) == 0 ? a[current] : pc;
                    case VmOps.IFNE -> pc = popInt(stack, --sp) != 0 ? a[current] : pc;
                    case VmOps.IFLT -> pc = popInt(stack, --sp) < 0 ? a[current] : pc;
                    case VmOps.IFGE -> pc = popInt(stack, --sp) >= 0 ? a[current] : pc;
                    case VmOps.IFGT -> pc = popInt(stack, --sp) > 0 ? a[current] : pc;
                    case VmOps.IFLE -> pc = popInt(stack, --sp) <= 0 ? a[current] : pc;
                    case VmOps.IF_ICMPEQ, VmOps.IF_ICMPNE, VmOps.IF_ICMPLT, VmOps.IF_ICMPGE,
                            VmOps.IF_ICMPGT, VmOps.IF_ICMPLE -> {
                        int v2 = popInt(stack, --sp);
                        int v1 = popInt(stack, --sp);
                        boolean take = switch (code) {
                            case VmOps.IF_ICMPEQ -> v1 == v2;
                            case VmOps.IF_ICMPNE -> v1 != v2;
                            case VmOps.IF_ICMPLT -> v1 < v2;
                            case VmOps.IF_ICMPGE -> v1 >= v2;
                            case VmOps.IF_ICMPGT -> v1 > v2;
                            default -> v1 <= v2;
                        };
                        pc = take ? a[current] : pc;
                    }
                    case VmOps.IF_ACMPEQ -> {
                        Object v2 = stack[--sp];
                        Object v1 = stack[--sp];
                        pc = unwrap(v1) == unwrap(v2) ? a[current] : pc;
                    }
                    case VmOps.IF_ACMPNE -> {
                        Object v2 = stack[--sp];
                        Object v1 = stack[--sp];
                        pc = unwrap(v1) != unwrap(v2) ? a[current] : pc;
                    }
                    case VmOps.IFNULL -> pc = unwrap(stack[--sp]) == null ? a[current] : pc;
                    case VmOps.IFNONNULL -> pc = unwrap(stack[--sp]) != null ? a[current] : pc;
                    case VmOps.GOTO -> pc = a[current];
                    case VmOps.TABLESWITCH -> {
                        int key = popInt(stack, --sp);
                        int[] targets = (int[]) extra[current];
                        pc = (key < a[current] || key > b[current]) ? targets[0] : targets[key - a[current] + 1];
                    }
                    case VmOps.LOOKUPSWITCH -> {
                        int key = popInt(stack, --sp);
                        int[] targets = (int[]) extra[current];
                        int target = targets[0];
                        for (int i = 1; i < targets.length; i += 2) {
                            if (targets[i] == key) {
                                target = targets[i + 1];
                                break;
                            }
                        }
                        pc = target;
                    }
                    case VmOps.IRETURN -> {
                        return popInt(stack, --sp);
                    }
                    case VmOps.LRETURN -> {
                        return popLong(stack, --sp);
                    }
                    case VmOps.FRETURN -> {
                        return popFloat(stack, --sp);
                    }
                    case VmOps.DRETURN -> {
                        return popDouble(stack, --sp);
                    }
                    case VmOps.ARETURN -> {
                        return unwrap(stack[--sp]);
                    }
                    case VmOps.RETURN -> {
                        return null;
                    }
                    case VmOps.GETSTATIC -> {
                        MemberRef ref = (MemberRef) pool[a[current]];
                        stack[sp++] = coerce(getFieldValue(ref, null), ref.desc());
                    }
                    case VmOps.PUTSTATIC -> {
                        MemberRef ref = (MemberRef) pool[a[current]];
                        Object value = unwrap(stack[--sp]);
                        setFieldValue(ref, null, value);
                    }
                    case VmOps.GETFIELD -> {
                        MemberRef ref = (MemberRef) pool[a[current]];
                        Object obj = unwrap(stack[--sp]);
                        stack[sp++] = coerce(getFieldValue(ref, obj), ref.desc());
                    }
                    case VmOps.PUTFIELD -> {
                        MemberRef ref = (MemberRef) pool[a[current]];
                        Object value = unwrap(stack[--sp]);
                        Object obj = unwrap(stack[--sp]);
                        setFieldValue(ref, obj, value);
                    }
                    case VmOps.INVOKESTATIC, VmOps.INVOKEVIRTUAL, VmOps.INVOKESPECIAL, VmOps.INVOKEINTERFACE -> {
                        MemberRef ref = (MemberRef) pool[a[current]];
                        CallResult result = invoke(code, ref, stack, sp);
                        sp = result.sp();
                        if (result.hasValue()) {
                            stack[sp++] = result.value();
                        }
                    }
                    case VmOps.NEW -> stack[sp++] = new VmObject();
                    case VmOps.CHECKCAST -> {
                        Class<?> target = typeToClass((String) pool[a[current]]);
                        Object value = unwrap(stack[sp - 1]);
                        if (value != null && !target.isInstance(value)) {
                            throw new ClassCastException("cannot cast " + value.getClass().getName()
                                    + " to " + target.getName());
                        }
                        stack[sp - 1] = value;
                    }
                    case VmOps.INSTANCEOF -> {
                        Class<?> target = typeToClass((String) pool[a[current]]);
                        Object value = unwrap(stack[sp - 1]);
                        stack[sp - 1] = value != null && target.isInstance(value) ? 1 : 0;
                    }
                    case VmOps.ANEWARRAY -> {
                        int count = popInt(stack, --sp);
                        Class<?> component = typeToClass((String) pool[a[current]]);
                        stack[sp++] = Array.newInstance(component, count);
                    }
                    case VmOps.NEWARRAY -> {
                        int count = popInt(stack, --sp);
                        Class<?> component = switch (a[current]) {
                            case 4 -> boolean.class;
                            case 5 -> char.class;
                            case 6 -> float.class;
                            case 7 -> double.class;
                            case 8 -> byte.class;
                            case 9 -> short.class;
                            case 10 -> int.class;
                            case 11 -> long.class;
                            default -> throw new ShieldException("VM NEWARRAY 类型非法：" + a[current]);
                        };
                        stack[sp++] = Array.newInstance(component, count);
                    }
                    case VmOps.ARRAYLENGTH -> stack[sp - 1] = Array.getLength(unwrap(stack[sp - 1]));
                    case VmOps.ATHROW -> {
                        Object exception = unwrap(stack[--sp]);
                        if (exception == null) {
                            throw new NullPointerException("VM 抛出 null");
                        }
                        throw sneakyThrow((Throwable) exception);
                    }
                    default -> throw new ShieldException("VM 不支持指令：" + code + " @pc=" + current);
                }
                } catch (ShieldException internal) {
                    throw internal;
                } catch (Throwable failure) {
                    int handler = findHandler(current, failure);
                    if (handler < 0) {
                        throw sneakyThrow(failure);
                    }
                    sp = 0;
                    stack[sp++] = failure;
                    pc = handler;
                    continue;
                }
                if (sp > stack.length - 2) {
                    Object[] grown = new Object[stack.length * 2];
                    System.arraycopy(stack, 0, grown, 0, stack.length);
                    stack = grown;
                }
            }
        }

        private int findHandler(int pc, Throwable failure) {
            for (Handler handler : handlers) {
                if (pc < handler.start || pc >= handler.end) {
                    continue;
                }
                if (handler.type.isEmpty()) {
                    return handler.target;
                }
                try {
                    Class<?> type = typeToClass(handler.type);
                    if (type.isInstance(failure)) {
                        return handler.target;
                    }
                } catch (RuntimeException ignored) {
                    // 捕获类型不可达时不匹配该处理器
                }
            }
            return -1;
        }

        private record CallResult(int sp, Object value, boolean hasValue) {
        }

        private static Object getFieldValue(MemberRef ref, Object target) {
            try {
                Field field = findField(loadClass(ref.owner()), ref.name());
                field.setAccessible(true);
                return field.get(target);
            } catch (ReflectiveOperationException e) {
                throw new ShieldException("VM 读取字段失败：" + ref.owner() + "#" + ref.name(), e);
            }
        }

        private static void setFieldValue(MemberRef ref, Object target, Object value) {
            try {
                Field field = findField(loadClass(ref.owner()), ref.name());
                field.setAccessible(true);
                field.set(target, coerce(value, field.getType()));
            } catch (ReflectiveOperationException e) {
                throw new ShieldException("VM 写入字段失败：" + ref.owner() + "#" + ref.name(), e);
            }
        }

        private CallResult invoke(int opcode, MemberRef ref, Object[] stack, int sp) {
            List<String> argDescs = argDescriptors(ref.desc());
            Object[] argv = new Object[argDescs.size()];
            for (int i = argDescs.size() - 1; i >= 0; i--) {
                argv[i] = toArgument(unwrap(stack[--sp]), argDescs.get(i));
            }
            Object receiver = opcode == VmOps.INVOKESTATIC ? null : stack[--sp];
            Class<?> owner = loadClass(ref.owner());
            Class<?>[] parameterTypes = new Class<?>[argDescs.size()];
            for (int i = 0; i < argDescs.size(); i++) {
                parameterTypes[i] = typeToClass(argDescs.get(i));
            }
            try {
                if (opcode == VmOps.INVOKESPECIAL && "<init>".equals(ref.name())) {
                    if (!(receiver instanceof VmObject placeholder)) {
                        throw new ShieldException("VM 构造器调用缺少未初始化对象");
                    }
                    Constructor<?> ctor = owner.getDeclaredConstructor(parameterTypes);
                    ctor.setAccessible(true);
                    placeholder.value = ctor.newInstance(argv);
                    return new CallResult(sp, null, false);
                }
                Method method = findMethod(owner, ref.name(), parameterTypes);
                method.setAccessible(true);
                Object result = method.invoke(unwrap(receiver), argv);
                String returnDesc = returnDesc(ref.desc());
                if ("V".equals(returnDesc)) {
                    return new CallResult(sp, null, false);
                }
                return new CallResult(sp, coerce(result, returnDesc), true);
            } catch (InvocationTargetException e) {
                Throwable cause = e.getCause() == null ? e : e.getCause();
                throw sneakyThrow(cause);
            } catch (ReflectiveOperationException e) {
                throw new ShieldException("VM 调用失败：" + ref.owner() + "#" + ref.name() + ref.desc(), e);
            }
        }

        private static Object arrayGet(Object array, int index, int opcode) {
            Object value = Array.get(array, index);
            return switch (opcode) {
                case VmOps.BALOAD -> value instanceof Boolean b ? (b ? 1 : 0) : ((Number) value).intValue();
                case VmOps.CALOAD -> (int) ((Character) value);
                case VmOps.SALOAD -> ((Number) value).intValue();
                default -> value;
            };
        }

        private static void arraySet(Object array, int index, Object value, int opcode) {
            switch (opcode) {
                case VmOps.BASTORE -> {
                    if (array instanceof boolean[]) {
                        Array.set(array, index, ((Number) value).intValue() != 0);
                    } else {
                        Array.set(array, index, (byte) ((Number) value).intValue());
                    }
                }
                case VmOps.CASTORE -> Array.set(array, index, (char) ((Number) value).intValue());
                case VmOps.SASTORE -> Array.set(array, index, (short) ((Number) value).intValue());
                default -> Array.set(array, index, value);
            }
        }
    }

    private static boolean isCat2(Object value) {
        return value instanceof Long || value instanceof Double;
    }

    private static Object unwrap(Object value) {
        if (value instanceof VmObject vm) {
            if (vm.value == null) {
                throw new ShieldException("VM 使用了尚未构造完成的对象");
            }
            return vm.value;
        }
        return value;
    }

    private static int popInt(Object[] stack, int index) {
        return ((Number) stack[index]).intValue();
    }

    private static long popLong(Object[] stack, int index) {
        return ((Number) stack[index]).longValue();
    }

    private static float popFloat(Object[] stack, int index) {
        return ((Number) stack[index]).floatValue();
    }

    private static double popDouble(Object[] stack, int index) {
        return ((Number) stack[index]).doubleValue();
    }

    private static ClassLoader loader() {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        return loader == null ? ShieldVm.class.getClassLoader() : loader;
    }

    private static Class<?> loadClass(String internalName) {
        return typeToClass("L" + internalName + ";");
    }

    private static List<String> argDescriptors(String methodDesc) {
        List<String> result = new ArrayList<>();
        int i = 1;
        while (i < methodDesc.length() && methodDesc.charAt(i) != ')') {
            int start = i;
            while (methodDesc.charAt(i) == '[') {
                i++;
            }
            if (methodDesc.charAt(i) == 'L') {
                i = methodDesc.indexOf(';', i) + 1;
            } else {
                i++;
            }
            result.add(methodDesc.substring(start, i));
        }
        return result;
    }

    private static String returnDesc(String methodDesc) {
        return methodDesc.substring(methodDesc.indexOf(')') + 1);
    }

    private static int descSize(String desc) {
        return ("J".equals(desc) || "D".equals(desc)) ? 2 : 1;
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> RuntimeException sneakyThrow(Throwable throwable) throws T {
        throw (T) throwable;
    }

    private static Class<?> typeToClass(String descriptorOrInternal) {
        try {
            if (descriptorOrInternal.length() == 1) {
                return switch (descriptorOrInternal.charAt(0)) {
                    case 'V' -> void.class;
                    case 'Z' -> boolean.class;
                    case 'C' -> char.class;
                    case 'B' -> byte.class;
                    case 'S' -> short.class;
                    case 'I' -> int.class;
                    case 'F' -> float.class;
                    case 'J' -> long.class;
                    case 'D' -> double.class;
                    default -> throw new ShieldException("VM 类型描述符非法：" + descriptorOrInternal);
                };
            }
            String name;
            if (descriptorOrInternal.startsWith("[")) {
                name = descriptorOrInternal.replace('/', '.');
            } else if (descriptorOrInternal.startsWith("L") && descriptorOrInternal.endsWith(";")) {
                name = descriptorOrInternal.substring(1, descriptorOrInternal.length() - 1).replace('/', '.');
            } else {
                name = descriptorOrInternal.replace('/', '.');
            }
            return Class.forName(name, false, loader());
        } catch (ClassNotFoundException e) {
            throw new ShieldException("VM 找不到类：" + descriptorOrInternal, e);
        }
    }

    /**
     * 把 Java 值规整成 VM 操作数栈上的计算类型：boolean/byte/char/short 在 JVM 栈上都是 int，
     * 统一存成 Integer；这样 IFEQ/IFNE/IRETURN 等按 int 弹栈的指令不会拿到 Boolean。
     */
    private static Object coerce(Object value, String desc) {
        if (value == null) {
            return null;
        }
        return switch (desc.charAt(0)) {
            case 'Z' -> value instanceof Boolean b
                    ? (b ? 1 : 0)
                    : (((Number) value).intValue() != 0 ? 1 : 0);
            case 'C' -> value instanceof Character c ? (int) c.charValue() : ((Number) value).intValue();
            case 'B' -> value instanceof Byte b ? (int) b.byteValue() : ((Number) value).intValue();
            case 'S' -> value instanceof Short s ? (int) s.shortValue() : ((Number) value).intValue();
            case 'I' -> value instanceof Integer i ? i : ((Number) value).intValue();
            case 'F' -> value instanceof Float f ? f : ((Number) value).floatValue();
            case 'J' -> value instanceof Long l ? l : ((Number) value).longValue();
            case 'D' -> value instanceof Double d ? d : ((Number) value).doubleValue();
            default -> value;
        };
    }

    /**
     * 把 VM 栈上的值转换成反射调用需要的实参包装类型（boolean→Boolean、char→Character 等）。
     */
    private static Object toArgument(Object value, String desc) {
        if (value == null) {
            return null;
        }
        return switch (desc.charAt(0)) {
            case 'Z' -> value instanceof Boolean b ? b : ((Number) value).intValue() != 0;
            case 'C' -> value instanceof Character c ? c : (char) ((Number) value).intValue();
            case 'B' -> value instanceof Byte b ? b : (byte) ((Number) value).intValue();
            case 'S' -> value instanceof Short s ? s : (short) ((Number) value).intValue();
            case 'I' -> value instanceof Integer i ? i : ((Number) value).intValue();
            case 'F' -> value instanceof Float f ? f : ((Number) value).floatValue();
            case 'J' -> value instanceof Long l ? l : ((Number) value).longValue();
            case 'D' -> value instanceof Double d ? d : ((Number) value).doubleValue();
            default -> value;
        };
    }

    private static Object coerce(Object value, Class<?> type) {
        if (value == null) {
            return null;
        }
        if (type == boolean.class) {
            return value instanceof Boolean b ? b : ((Number) value).intValue() != 0;
        }
        if (type == char.class) {
            return value instanceof Character c ? c : (char) ((Number) value).intValue();
        }
        if (type == byte.class) {
            return value instanceof Byte b ? b : (byte) ((Number) value).intValue();
        }
        if (type == short.class) {
            return value instanceof Short s ? s : (short) ((Number) value).intValue();
        }
        if (type == int.class) {
            return value instanceof Integer i ? i : ((Number) value).intValue();
        }
        if (type == long.class) {
            return value instanceof Long l ? l : ((Number) value).longValue();
        }
        if (type == float.class) {
            return value instanceof Float f ? f : ((Number) value).floatValue();
        }
        if (type == double.class) {
            return value instanceof Double d ? d : ((Number) value).doubleValue();
        }
        return value;
    }

    private static Field findField(Class<?> owner, String name) throws NoSuchFieldException {
        Class<?> current = owner;
        while (current != null) {
            try {
                return current.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                current = current.getSuperclass();
            }
        }
        return owner.getField(name);
    }

    private static Method findMethod(Class<?> owner, String name, Class<?>[] parameterTypes)
            throws NoSuchMethodException {
        Class<?> current = owner;
        while (current != null) {
            try {
                return current.getDeclaredMethod(name, parameterTypes);
            } catch (NoSuchMethodException ignored) {
                current = current.getSuperclass();
            }
        }
        for (Class<?> anInterface : owner.getInterfaces()) {
            try {
                return anInterface.getMethod(name, parameterTypes);
            } catch (NoSuchMethodException ignored) {
                // 继续找下一个接口
            }
        }
        return owner.getMethod(name, parameterTypes);
    }
}
