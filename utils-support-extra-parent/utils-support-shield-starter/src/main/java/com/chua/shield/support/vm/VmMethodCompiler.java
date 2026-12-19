package com.chua.shield.support.vm;

import com.chua.shield.support.ShieldException;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 把方法字节码编译成自定义 VM 指令流（VMP 虚拟化）。
 *
 * <p>指令码直接复用 JVM 操作码数值，指令流被序列化为：
 * 常量池（字符串/数值/成员引用） + 指令序列。运行时由 {@code ShieldVm} 解释执行，
 * 原方法体从 class 中移除，只留下对 {@code ShieldVm.invoke} 的调用。</p>
 *
 * <p>不支持的指令（{@code invokedynamic}、{@code multianewarray}、{@code jsr/ret}、{@code monitorenter/exit}）
 * 会让打包直接失败并指明方法，不做静默跳过。</p>
 */
public final class VmMethodCompiler {

    private static final int POOL_STRING = 1;
    private static final int POOL_INT = 2;
    private static final int POOL_LONG = 3;
    private static final int POOL_FLOAT = 4;
    private static final int POOL_DOUBLE = 5;
    private static final int POOL_MEMBER = 6;
    private static final int POOL_TYPE = 7;

    private VmMethodCompiler() {
    }

    /**
     * 编译一个方法体。
     *
     * @param className 所属类内部名（仅用于报错定位）
     * @return VM 指令流字节；方法为空（abstract/native）返回 null
     */
    public static byte[] compile(String className, MethodNode method) {
        if ((method.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
            return null;
        }
        InsnList instructions = method.instructions;
        Map<LabelNode, Integer> labelIndex = new HashMap<>();
        int index = 0;
        for (AbstractInsnNode node = instructions.getFirst(); node != null; node = node.getNext()) {
            if (node instanceof LabelNode label) {
                labelIndex.put(label, index);
            } else if (node.getOpcode() >= 0) {
                index++;
            }
        }
        List<PoolEntry> pool = new ArrayList<>();
        Map<String, Integer> poolIndex = new LinkedHashMap<>();
        ByteArrayOutputStream bytecode = new ByteArrayOutputStream();
        DataOutputStream code = new DataOutputStream(bytecode);
        try {
            for (AbstractInsnNode node = instructions.getFirst(); node != null; node = node.getNext()) {
                int opcode = node.getOpcode();
                if (opcode < 0) {
                    continue;
                }
                switch (node) {
                    case VarInsnNode var -> {
                        if (opcode == Opcodes.RET) {
                            throw unsupported(className, method.name, "ret");
                        }
                        code.writeByte(opcode);
                        code.writeInt(var.var);
                    }
                    case IntInsnNode intInsn -> {
                        code.writeByte(opcode);
                        code.writeInt(intInsn.operand);
                    }
                    case LdcInsnNode ldc -> {
                        code.writeByte(opcode);
                        code.writeInt(pool(pool, poolIndex, ldc.cst));
                    }
                    case FieldInsnNode field -> {
                        code.writeByte(opcode);
                        code.writeInt(pool(pool, poolIndex,
                                new Member(opcode, field.owner, field.name, field.desc)));
                    }
                    case MethodInsnNode call -> {
                        if (opcode == Opcodes.INVOKEDYNAMIC) {
                            throw unsupported(className, method.name, "invokedynamic");
                        }
                        if (opcode == Opcodes.INVOKESPECIAL && !"<init>".equals(call.name)) {
                            // 反射 Method.invoke 走动态分派，无法还原 super/私有 invokespecial 语义
                            throw unsupported(className, method.name, "invokespecial " + call.owner + "#" + call.name);
                        }
                        code.writeByte(opcode);
                        code.writeInt(pool(pool, poolIndex,
                                new Member(opcode, call.owner, call.name, call.desc)));
                    }
                    case TypeInsnNode type -> {
                        code.writeByte(opcode);
                        code.writeInt(pool(pool, poolIndex, type.desc));
                    }
                    case IincInsnNode iinc -> {
                        code.writeByte(opcode);
                        code.writeInt(iinc.var);
                        code.writeInt(iinc.incr);
                    }
                    case JumpInsnNode jump -> {
                        if (opcode == Opcodes.JSR) {
                            throw unsupported(className, method.name, "jsr");
                        }
                        Integer target = labelIndex.get(jump.label);
                        if (target == null) {
                            throw unsupported(className, method.name, "jump to unknown label");
                        }
                        code.writeByte(opcode);
                        code.writeInt(target);
                    }
                    case TableSwitchInsnNode table -> {
                        code.writeByte(opcode);
                        code.writeInt(table.min);
                        code.writeInt(table.max);
                        code.writeInt(labelIndex.getOrDefault(table.dflt, -1));
                        for (LabelNode label : table.labels) {
                            code.writeInt(labelIndex.getOrDefault(label, -1));
                        }
                    }
                    case LookupSwitchInsnNode lookup -> {
                        code.writeByte(opcode);
                        code.writeInt(labelIndex.getOrDefault(lookup.dflt, -1));
                        code.writeInt(lookup.keys.size());
                        for (int i = 0; i < lookup.keys.size(); i++) {
                            code.writeInt(lookup.keys.get(i));
                            code.writeInt(labelIndex.getOrDefault(lookup.labels.get(i), -1));
                        }
                    }
                    default -> {
                        if (opcode == Opcodes.INVOKEDYNAMIC || opcode == Opcodes.MULTIANEWARRAY
                                || opcode == Opcodes.MONITORENTER || opcode == Opcodes.MONITOREXIT
                                || opcode == Opcodes.JSR || opcode == Opcodes.RET) {
                            throw unsupported(className, method.name, opcodeName(opcode));
                        }
                        code.writeByte(opcode);
                    }
                }
            }
            code.flush();
        } catch (IOException e) {
            throw new ShieldException("编译 VM 指令失败：" + className + "#" + method.name, e);
        }

        try {
            List<Handler> handlers = new ArrayList<>();
            for (TryCatchBlockNode block : method.tryCatchBlocks) {
                Integer start = labelIndex.get(block.start);
                Integer end = labelIndex.get(block.end);
                Integer target = labelIndex.get(block.handler);
                if (start == null || end == null || target == null) {
                    throw unsupported(className, method.name, "try-catch label");
                }
                handlers.add(new Handler(start, end, target, block.type == null ? "" : block.type));
            }
            byte[] bytecodeBytes = bytecode.toByteArray();
            try (ByteArrayOutputStream out = new ByteArrayOutputStream();
                 DataOutputStream data = new DataOutputStream(out)) {
                data.writeBytes("CVM2");
                data.writeUTF(method.desc);
                data.writeBoolean((method.access & Opcodes.ACC_STATIC) != 0);
                data.writeInt(pool.size());
                for (PoolEntry entry : pool) {
                    switch (entry) {
                        case StringEntry string -> {
                            data.writeByte(POOL_STRING);
                            data.writeUTF(string.value());
                        }
                        case IntEntry integer -> {
                            data.writeByte(POOL_INT);
                            data.writeInt(integer.value());
                        }
                        case LongEntry l -> {
                            data.writeByte(POOL_LONG);
                            data.writeLong(l.value());
                        }
                        case FloatEntry f -> {
                            data.writeByte(POOL_FLOAT);
                            data.writeFloat(f.value());
                        }
                        case DoubleEntry d -> {
                            data.writeByte(POOL_DOUBLE);
                            data.writeDouble(d.value());
                        }
                        case MemberEntry m -> {
                            data.writeByte(POOL_MEMBER);
                            data.writeInt(m.member().opcode());
                            data.writeUTF(m.member().owner());
                            data.writeUTF(m.member().name());
                            data.writeUTF(m.member().desc());
                        }
                        case TypeEntry t -> {
                            data.writeByte(POOL_TYPE);
                            data.writeUTF(t.desc());
                        }
                    }
                }
                data.writeInt(handlers.size());
                for (Handler handler : handlers) {
                    data.writeInt(handler.start());
                    data.writeInt(handler.end());
                    data.writeInt(handler.target());
                    data.writeUTF(handler.type());
                }
                data.writeInt(index);
                data.write(bytecodeBytes);
                data.flush();
                return out.toByteArray();
            }
        } catch (IOException e) {
            throw new ShieldException("序列化 VM 程序失败：" + className + "#" + method.name, e);
        }
    }

    /**
     * 判断方法是否包含可被 VMP 处理的方法体。
     */
    public static boolean eligible(MethodNode method) {
        if ((method.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
            return false;
        }
        return !method.name.startsWith("<");
    }

    private static int pool(List<PoolEntry> pool, Map<String, Integer> index, Object value) {
        PoolEntry entry = switch (value) {
            case String s -> new StringEntry(s);
            case Integer i -> new IntEntry(i);
            case Long l -> new LongEntry(l);
            case Float f -> new FloatEntry(f);
            case Double d -> new DoubleEntry(d);
            case Member m -> new MemberEntry(m);
            case Type t -> {
                if (t.getSort() == Type.METHOD) {
                    throw new ShieldException("VM 不支持方法类型常量：" + t);
                }
                yield new TypeEntry(t.getDescriptor());
            }
            case org.objectweb.asm.Handle h -> throw new ShieldException("VM 不支持方法句柄常量：" + h);
            default -> throw new ShieldException("VM 不支持常量类型：" + value.getClass().getName());
        };
        String key = switch (entry) {
            case StringEntry s -> "S:" + s.value();
            case IntEntry i -> "I:" + i.value();
            case LongEntry l -> "J:" + l.value();
            case FloatEntry f -> "F:" + f.value();
            case DoubleEntry d -> "D:" + d.value();
            case MemberEntry m -> "M:" + m.member();
            case TypeEntry t -> "T:" + t.desc();
        };
        Integer existing = index.get(key);
        if (existing != null) {
            return existing;
        }
        int position = pool.size();
        pool.add(entry);
        index.put(key, position);
        return position;
    }

    private static ShieldException unsupported(String className, String method, String what) {
        return new ShieldException("VMP 不支持 " + className + "#" + method + " 中的指令：" + what);
    }

    private static String opcodeName(int opcode) {
        return switch (opcode) {
            case Opcodes.INVOKEDYNAMIC -> "invokedynamic";
            case Opcodes.MULTIANEWARRAY -> "multianewarray";
            case Opcodes.MONITORENTER -> "monitorenter";
            case Opcodes.MONITOREXIT -> "monitorexit";
            case Opcodes.JSR -> "jsr";
            case Opcodes.RET -> "ret";
            default -> "opcode-" + opcode;
        };
    }

    /** 常量池成员引用。 */
    public record Member(int opcode, String owner, String name, String desc) {
    }

    /** 异常处理器表项：PC 为 VM 指令索引区间 [start, end)，type 为空表示 any（finally）。 */
    private record Handler(int start, int end, int target, String type) {
    }

    private sealed interface PoolEntry permits StringEntry, IntEntry, LongEntry, FloatEntry, DoubleEntry, MemberEntry, TypeEntry {
    }

    private record StringEntry(String value) implements PoolEntry {
    }

    private record TypeEntry(String desc) implements PoolEntry {
    }

    private record IntEntry(int value) implements PoolEntry {
    }

    private record LongEntry(long value) implements PoolEntry {
    }

    private record FloatEntry(float value) implements PoolEntry {
    }

    private record DoubleEntry(double value) implements PoolEntry {
    }

    private record MemberEntry(Member member) implements PoolEntry {
    }
}
