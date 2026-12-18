package com.chua.shield.support.nativeimage;

import com.chua.shield.support.ShieldException;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.BasicInterpreter;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 把 Java 静态方法编译成 C 源码（随后由 gcc/clang 编译成 DLL/SO/DYLIB，方法体不再存在于 class 中）。
 *
 * <p>支持子集（标量整数/长整型运算与结构化控制流）：</p>
 * <ul>
 *   <li>参数/返回值：{@code int}/{@code long}/{@code boolean}/{@code byte}/{@code char}/{@code short}（统一按 32 位整数）、
 *       {@code long}、{@code void}</li>
 *   <li>指令：常量、ILOAD/LSTORE/LLOAD/…、IADD/ISUB/IMUL/IDIV/IREM/IAND/IOR/IXOR/ISHL/ISHR/IUSHR/INEG、
 *       LADD/…/LNEG、IINC、I2L/L2I/I2B/I2C/I2S/LCMP、IFEQ..IFLE、IF_ICMP*、GOTO、TABLESWITCH/LOOKUPSWITCH、
 *       IRETURN/LRETURN/RETURN、POP/DUP/NOP</li>
 * </ul>
 *
 * <p>命中对象/数组/字段/方法调用/浮点等不支持的指令时打包直接失败并指明方法，不做静默降级。
 * 仅支持 {@code static} 方法。</p>
 */
public final class NativeMethodCompiler {

    private NativeMethodCompiler() {
    }

    /**
     * 编译结果。
     */
    public record CompiledNative(String id, String cSource, String signature) {
    }

    /**
     * 尝试把方法编译为 C 源码；不满足条件抛 {@link ShieldException}。
     *
     * @param id       生成的原生函数标识（已按类名#方法#签名哈希生成）
     * @param className 类内部名（报错定位用）
     */
    public static CompiledNative compile(String id, String className, MethodNode method) {
        if ((method.access & Opcodes.ACC_STATIC) == 0) {
            throw new ShieldException("本地化编译只支持 static 方法：" + className + "#" + method.name);
        }
        if ((method.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
            throw new ShieldException("本地化编译需要方法体：" + className + "#" + method.name);
        }
        Type[] argTypes = Type.getArgumentTypes(method.desc);
        Type returnType = Type.getReturnType(method.desc);
        StringBuilder params = new StringBuilder();
        Map<Integer, String> paramBySlot = new HashMap<>();
        Map<Integer, String> localType = new HashMap<>();
        int slot = 0;
        for (int i = 0; i < argTypes.length; i++) {
            String jvmType = normalize(argTypes[i]);
            localType.put(slot, jvmType);
            paramBySlot.put(slot, "p" + i);
            if (params.length() > 0) {
                params.append(", ");
            }
            params.append(cType(jvmType)).append(' ').append("p").append(i);
            slot += argTypes[i].getSize();
        }
        String retJvmType = returnType.getSort() == Type.VOID ? "V" : normalize(returnType);
        String funcName = "shield_native_" + id;
        StringBuilder body = new StringBuilder();
        List<StackValue> stack = new ArrayList<>();
        Map<LabelNode, Integer> labelIds = new HashMap<>();
        Map<LabelNode, String> labelNames = new HashMap<>();
        int labelCounter = 0;
        for (AbstractInsnNode node = method.instructions.getFirst(); node != null; node = node.getNext()) {
            if (node instanceof LabelNode label) {
                labelIds.put(label, labelCounter);
                labelNames.put(label, "L" + (labelCounter++));
            }
        }
        int maxStack = Math.max(8, method.maxStack + 2);
        int maxLocal = Math.max(method.maxLocals, slot + 2);
        Frame<BasicValue>[] frames;
        try {
            frames = new Analyzer<>(new BasicInterpreter()).analyze(className, method);
        } catch (Exception e) {
            throw new ShieldException("native 方法编译分析失败：" + className + "#" + method.name
                    + "：" + e.getMessage(), e);
        }

        for (AbstractInsnNode node = method.instructions.getFirst(); node != null; node = node.getNext()) {
            int opcode = node.getOpcode();
            if (node instanceof LabelNode label) {
                syncStack(stack, node, method, frames, className);
                body.append(labelNames.get(label)).append(": ;\n");
                continue;
            }
            if (opcode < 0) {
                continue;
            }
            syncStack(stack, node, method, frames, className);
            switch (node) {
                case VarInsnNode var -> {
                    switch (opcode) {
                        case Opcodes.ILOAD -> push(body, stack, requireLocal(localType, var.var, "I", className, method), "I");
                        case Opcodes.LLOAD -> push(body, stack, requireLocal(localType, var.var, "J", className, method), "J");
                        case Opcodes.ISTORE -> store(body, stack, localType, var.var, "I", className, method);
                        case Opcodes.LSTORE -> store(body, stack, localType, var.var, "J", className, method);
                        default -> throw unsupported(className, method, opcodeName(opcode));
                    }
                }
                case IincInsnNode iinc -> {
                    requireLocal(localType, iinc.var, "I", className, method);
                    body.append("  l").append(iinc.var).append(" += ").append(iinc.incr).append(";\n");
                }
                case LdcInsnNode ldc -> {
                    if (ldc.cst instanceof Integer value) {
                        push(body, stack, Integer.toString(value), "I");
                    } else if (ldc.cst instanceof Long value) {
                        push(body, stack, value + "LL", "J");
                    } else {
                        throw unsupported(className, method, "LDC " + ldc.cst.getClass().getSimpleName());
                    }
                }
                case IntInsnNode intInsn -> {
                    if (opcode == Opcodes.BIPUSH || opcode == Opcodes.SIPUSH) {
                        push(body, stack, Integer.toString(intInsn.operand), "I");
                    } else {
                        throw unsupported(className, method, opcodeName(opcode));
                    }
                }
                case JumpInsnNode jump -> emitJump(body, stack, jump, labelNames, className, method);
                case TableSwitchInsnNode table -> {
                    String key = pop(stack);
                    body.append("  switch (").append(key).append(") {\n");
                    for (int i = 0; i < table.labels.size(); i++) {
                        body.append("    case ").append(table.min + i).append(": goto ")
                                .append(labelNames.get(table.labels.get(i))).append(";\n");
                    }
                    body.append("    default: goto ").append(labelNames.get(table.dflt)).append(";\n  }\n");
                }
                case LookupSwitchInsnNode lookup -> {
                    String key = pop(stack);
                    body.append("  switch (").append(key).append(") {\n");
                    for (int i = 0; i < lookup.keys.size(); i++) {
                        body.append("    case ").append(lookup.keys.get(i)).append(": goto ")
                                .append(labelNames.get(lookup.labels.get(i))).append(";\n");
                    }
                    body.append("    default: goto ").append(labelNames.get(lookup.dflt)).append(";\n  }\n");
                }
                default -> {
                    if (!emitSimple(body, stack, opcode, className, method, retJvmType)) {
                        throw unsupported(className, method, opcodeName(opcode));
                    }
                }
            }
        }

        StringBuilder c = new StringBuilder();
        c.append("/* generated by chua-shield native method compiler */\n");
        c.append("#include <stdint.h>\n");
        c.append("#ifdef _WIN32\n#define SHIELD_EXPORT __declspec(dllexport)\n")
                .append("#else\n#define SHIELD_EXPORT __attribute__((visibility(\"default\")))\n#endif\n\n");
        String cReturn = retJvmType.equals("V") ? "void" : cType(retJvmType);
        c.append("SHIELD_EXPORT ").append(cReturn).append(' ').append(funcName)
                .append('(').append(params.length() == 0 ? "void" : params).append(") {\n");
        // 局部变量声明
        for (int i = 0; i < maxLocal; i++) {
            String type = localType.get(i);
            if (type == null) {
                continue;
            }
            String initial = paramBySlot.containsKey(i) ? paramBySlot.get(i) : "0";
            c.append("  ").append(cType(type)).append(" l").append(i).append(" = ").append(initial).append(";\n");
        }
        // JVM 局部变量槽可能被 long 占用第二槽导致类型冲突：该槽不再单独声明（上面的 map 已处理）
        for (int i = 0; i < maxStack; i++) {
            c.append("  int32_t s").append(i).append("_I = 0; int64_t s").append(i).append("_J = 0;\n");
        }
        c.append(body);
        c.append("  return ").append(defaultReturn(retJvmType)).append(";\n}\n");
        return new CompiledNative(id, c.toString(), method.desc);
    }

    private static boolean emitSimple(StringBuilder body, List<StackValue> stack, int opcode,
                                      String className, MethodNode method, String retType) {
        switch (opcode) {
            case Opcodes.NOP -> {
                return true;
            }
            case Opcodes.ICONST_M1 -> push(body, stack, "-1", "I");
            case Opcodes.ICONST_0 -> push(body, stack, "0", "I");
            case Opcodes.ICONST_1 -> push(body, stack, "1", "I");
            case Opcodes.ICONST_2 -> push(body, stack, "2", "I");
            case Opcodes.ICONST_3 -> push(body, stack, "3", "I");
            case Opcodes.ICONST_4 -> push(body, stack, "4", "I");
            case Opcodes.ICONST_5 -> push(body, stack, "5", "I");
            case Opcodes.LCONST_0 -> push(body, stack, "0LL", "J");
            case Opcodes.LCONST_1 -> push(body, stack, "1LL", "J");
            case Opcodes.POP -> pop(stack);
            case Opcodes.POP2 -> {
                StackValue top = stack.get(stack.size() - 1);
                pop(stack);
                if (top.type().equals("I")) {
                    pop(stack);
                }
            }
            case Opcodes.DUP -> {
                StackValue top = stack.get(stack.size() - 1);
                int depth = stack.size();
                body.append("  s").append(depth).append('_').append(top.type()).append(" = s")
                        .append(depth - 1).append('_').append(top.type()).append(";\n");
                stack.add(new StackValue(top.type()));
            }
            case Opcodes.IADD, Opcodes.ISUB, Opcodes.IMUL, Opcodes.IDIV, Opcodes.IREM,
                    Opcodes.IAND, Opcodes.IOR, Opcodes.IXOR, Opcodes.ISHL, Opcodes.ISHR -> {
                String b = popTyped(stack, "I", className, method);
                String a = popTyped(stack, "I", className, method);
                String op = switch (opcode) {
                    case Opcodes.IADD -> " + ";
                    case Opcodes.ISUB -> " - ";
                    case Opcodes.IMUL -> " * ";
                    case Opcodes.IDIV -> " / ";
                    case Opcodes.IREM -> " % ";
                    case Opcodes.IAND -> " & ";
                    case Opcodes.IOR -> " | ";
                    case Opcodes.IXOR -> " ^ ";
                    case Opcodes.ISHL -> " << ";
                    case Opcodes.ISHR -> " >> ";
                    default -> " >> ";
                };
                if (opcode == Opcodes.ISHL || opcode == Opcodes.ISHR || opcode == Opcodes.IUSHR) {
                    push(body, stack, "(int32_t)(" + a + " " + op + "((uint32_t)" + b + " & 31u))", "I");
                } else if (opcode == Opcodes.IUSHR) {
                    push(body, stack, "(int32_t)((uint32_t)" + a + " >>> (uint32_t)" + b + ")", "I");
                } else {
                    push(body, stack, "(int32_t)(" + a + op + b + ")", "I");
                }
            }
            case Opcodes.IUSHR -> {
                String b = popTyped(stack, "I", className, method);
                String a = popTyped(stack, "I", className, method);
                push(body, stack, "(int32_t)((uint32_t)" + a + " >> ((uint32_t)" + b + " & 31u))", "I");
            }
            case Opcodes.INEG -> {
                String a = popTyped(stack, "I", className, method);
                push(body, stack, "(-(int32_t)" + a + ")", "I");
            }
            case Opcodes.LADD, Opcodes.LSUB, Opcodes.LMUL, Opcodes.LDIV, Opcodes.LREM,
                    Opcodes.LAND, Opcodes.LOR, Opcodes.LXOR, Opcodes.LSHL, Opcodes.LSHR,
                    Opcodes.LUSHR -> {
                boolean shift = opcode == Opcodes.LSHL || opcode == Opcodes.LSHR || opcode == Opcodes.LUSHR;
                String b = shift ? popTyped(stack, "I", className, method) : popTyped(stack, "J", className, method);
                String a = popTyped(stack, "J", className, method);
                String expr = switch (opcode) {
                    case Opcodes.LADD -> "(int64_t)(" + a + " + " + b + ")";
                    case Opcodes.LSUB -> "(int64_t)(" + a + " - " + b + ")";
                    case Opcodes.LMUL -> "(int64_t)(" + a + " * " + b + ")";
                    case Opcodes.LDIV -> "(int64_t)(" + a + " / " + b + ")";
                    case Opcodes.LREM -> "(int64_t)(" + a + " % " + b + ")";
                    case Opcodes.LAND -> "(int64_t)(" + a + " & " + b + ")";
                    case Opcodes.LOR -> "(int64_t)(" + a + " | " + b + ")";
                    case Opcodes.LXOR -> "(int64_t)(" + a + " ^ " + b + ")";
                    case Opcodes.LSHL -> "(int64_t)((uint64_t)" + a + " << ((uint32_t)" + b + " & 63u))";
                    case Opcodes.LSHR -> "(int64_t)(" + a + " >> ((uint32_t)" + b + " & 63u))";
                    default -> "(int64_t)((uint64_t)" + a + " >> ((uint32_t)" + b + " & 63u))";
                };
                push(body, stack, expr, "J");
            }
            case Opcodes.LNEG -> {
                String a = popTyped(stack, "J", className, method);
                push(body, stack, "(-(int64_t)" + a + ")", "J");
            }
            case Opcodes.I2L -> {
                String a = popTyped(stack, "I", className, method);
                push(body, stack, "(int64_t)" + a, "J");
            }
            case Opcodes.L2I -> {
                String a = popTyped(stack, "J", className, method);
                push(body, stack, "(int32_t)" + a, "I");
            }
            case Opcodes.I2B -> {
                String a = popTyped(stack, "I", className, method);
                push(body, stack, "(int32_t)(int8_t)" + a, "I");
            }
            case Opcodes.I2C -> {
                String a = popTyped(stack, "I", className, method);
                push(body, stack, "(int32_t)(uint16_t)" + a, "I");
            }
            case Opcodes.I2S -> {
                String a = popTyped(stack, "I", className, method);
                push(body, stack, "(int32_t)(int16_t)" + a, "I");
            }
            case Opcodes.LCMP -> {
                String b = popTyped(stack, "J", className, method);
                String a = popTyped(stack, "J", className, method);
                push(body, stack, "((" + a + " < " + b + ") ? -1 : ((" + a + " > " + b + ") ? 1 : 0))", "I");
            }
            case Opcodes.IRETURN -> {
                if (!retType.equals("I")) {
                    throw unsupported(className, method, "IRETURN for " + retType);
                }
                body.append("  return ").append(popTyped(stack, "I", className, method)).append(";\n");
            }
            case Opcodes.LRETURN -> {
                if (!retType.equals("J")) {
                    throw unsupported(className, method, "LRETURN for " + retType);
                }
                body.append("  return ").append(popTyped(stack, "J", className, method)).append(";\n");
            }
            case Opcodes.RETURN -> body.append("  return;\n");
            default -> {
                return false;
            }
        }
        return true;
    }

    private static void emitJump(StringBuilder body, List<StackValue> stack, JumpInsnNode jump,
                                 Map<LabelNode, String> labels, String className, MethodNode method) {
        String target = labels.get(jump.label);
        int opcode = jump.getOpcode();
        switch (opcode) {
            case Opcodes.IFEQ -> body.append("  if (").append(popTyped(stack, "I", className, method)).append(" == 0) goto ").append(target).append(";\n");
            case Opcodes.IFNE -> body.append("  if (").append(popTyped(stack, "I", className, method)).append(" != 0) goto ").append(target).append(";\n");
            case Opcodes.IFLT -> body.append("  if (").append(popTyped(stack, "I", className, method)).append(" < 0) goto ").append(target).append(";\n");
            case Opcodes.IFGE -> body.append("  if (").append(popTyped(stack, "I", className, method)).append(" >= 0) goto ").append(target).append(";\n");
            case Opcodes.IFGT -> body.append("  if (").append(popTyped(stack, "I", className, method)).append(" > 0) goto ").append(target).append(";\n");
            case Opcodes.IFLE -> body.append("  if (").append(popTyped(stack, "I", className, method)).append(" <= 0) goto ").append(target).append(";\n");
            case Opcodes.IF_ICMPEQ, Opcodes.IF_ICMPNE, Opcodes.IF_ICMPLT, Opcodes.IF_ICMPGE,
                    Opcodes.IF_ICMPGT, Opcodes.IF_ICMPLE -> {
                String b = popTyped(stack, "I", className, method);
                String a = popTyped(stack, "I", className, method);
                String op = switch (opcode) {
                    case Opcodes.IF_ICMPEQ -> "==";
                    case Opcodes.IF_ICMPNE -> "!=";
                    case Opcodes.IF_ICMPLT -> "<";
                    case Opcodes.IF_ICMPGE -> ">=";
                    case Opcodes.IF_ICMPGT -> ">";
                    default -> "<=";
                };
                body.append("  if (").append(a).append(' ').append(op).append(' ').append(b)
                        .append(") goto ").append(target).append(";\n");
            }
            case Opcodes.GOTO -> body.append("  goto ").append(target).append(";\n");
            default -> throw unsupported(className, method, "jump " + opcodeName(opcode));
        }
    }

    private static void syncStack(List<StackValue> stack, AbstractInsnNode node, MethodNode method,
                                  Frame<BasicValue>[] frames, String className) {
        int idx = method.instructions.indexOf(node);
        if (idx < 0 || idx >= frames.length) {
            return;
        }
        Frame<BasicValue> frame = frames[idx];
        if (frame == null) {
            return;
        }
        stack.clear();
        for (int i = 0; i < frame.getStackSize(); i++) {
            BasicValue value = frame.getStack(i);
            Type type = value.getType();
            if (type == null) {
                throw unsupported(className, method, "无法推断栈类型");
            }
            String jvmType = switch (type.getSort()) {
                case Type.BOOLEAN, Type.BYTE, Type.CHAR, Type.SHORT, Type.INT -> "I";
                case Type.LONG -> "J";
                default -> throw unsupported(className, method, "不支持的栈值类型：" + type.getClassName());
            };
            stack.add(new StackValue(jvmType));
        }
    }

    private static void push(StringBuilder body, List<StackValue> stack, String expr, String type) {
        int depth = stack.size();
        body.append("  s").append(depth).append('_').append(type).append(" = ").append(expr).append(";\n");
        stack.add(new StackValue(type));
    }

    private static String pop(List<StackValue> stack) {
        if (stack.isEmpty()) {
            throw new ShieldException("native 方法编译栈下溢");
        }
        StackValue value = stack.remove(stack.size() - 1);
        return "s" + stack.size() + "_" + value.type();
    }

    private static String popTyped(List<StackValue> stack, String expected, String className, MethodNode method) {
        if (stack.isEmpty()) {
            throw new ShieldException("native 方法编译栈下溢：" + className + "#" + method.name);
        }
        StackValue value = stack.get(stack.size() - 1);
        if (!value.type().equals(expected)) {
            throw unsupported(className, method, "栈类型不匹配 期望 " + expected + " 实际 " + value.type());
        }
        return pop(stack);
    }

    private static void store(StringBuilder body, List<StackValue> stack, Map<Integer, String> localType,
                              int var, String type, String className, MethodNode method) {
        String existing = localType.putIfAbsent(var, type);
        if (existing != null && !existing.equals(type)) {
            throw new ShieldException("native 方法局部变量类型冲突：" + className + "#" + method.name + " slot=" + var);
        }
        String value = popTyped(stack, type, className, method);
        body.append("  l").append(var).append(" = ").append(value).append(";\n");
    }

    private static String requireLocal(Map<Integer, String> localType, int var, String type,
                                       String className, MethodNode method) {
        String existing = localType.putIfAbsent(var, type);
        if (existing != null && !existing.equals(type)) {
            throw new ShieldException("native 方法局部变量类型冲突：" + className + "#" + method.name + " slot=" + var);
        }
        return "l" + var;
    }

    private static String normalize(Type type) {
        return switch (type.getSort()) {
            case Type.VOID -> "V";
            case Type.BOOLEAN, Type.BYTE, Type.CHAR, Type.SHORT, Type.INT -> "I";
            case Type.LONG -> "J";
            default -> throw new ShieldException("native 方法编译只支持 int/long/boolean/byte/char/short 标量，遇到："
                    + type.getClassName());
        };
    }

    private static String cType(String jvmType) {
        return switch (jvmType) {
            case "I" -> "int32_t";
            case "J" -> "int64_t";
            case "V" -> "void";
            default -> throw new ShieldException("native 类型非法：" + jvmType);
        };
    }

    private static String defaultReturn(String retType) {
        return switch (retType) {
            case "V" -> "";
            case "J" -> "0";
            default -> "0";
        };
    }

    private static ShieldException unsupported(String className, MethodNode method, String what) {
        return new ShieldException("native 方法编译不支持 " + className + "#" + method.name + "：" + what);
    }

    private static String opcodeName(int opcode) {
        return switch (opcode) {
            case Opcodes.GETFIELD, Opcodes.PUTFIELD, Opcodes.GETSTATIC, Opcodes.PUTSTATIC -> "字段访问";
            case Opcodes.INVOKESTATIC, Opcodes.INVOKEVIRTUAL, Opcodes.INVOKESPECIAL,
                    Opcodes.INVOKEINTERFACE, Opcodes.INVOKEDYNAMIC -> "方法调用";
            case Opcodes.FADD, Opcodes.FSUB, Opcodes.FMUL, Opcodes.FDIV, Opcodes.DADD,
                    Opcodes.DSUB, Opcodes.DMUL, Opcodes.DDIV -> "浮点运算";
            case Opcodes.NEW, Opcodes.CHECKCAST, Opcodes.INSTANCEOF -> "对象操作";
            case Opcodes.ANEWARRAY, Opcodes.NEWARRAY, Opcodes.IALOAD, Opcodes.IASTORE -> "数组操作";
            case Opcodes.ACONST_NULL, Opcodes.ALOAD, Opcodes.ASTORE -> "引用操作";
            default -> "opcode-" + opcode;
        };
    }

    private record StackValue(String type) {
    }
}
