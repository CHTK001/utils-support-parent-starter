package com.chua.shield.support.pack;

import com.chua.shield.support.crypto.CryptoSupport;
import com.chua.shield.support.format.ShieldFormat;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.util.LinkedHashMap;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClassShieldTransformerTest {

    @Test
    void hardeningStripsDebugObfuscatesStringsAndControlFlow() throws Exception {
        String resource = AdvancedProtectionTest.class.getName().replace('.', '/') + ".class";
        byte[] original;
        try (var in = AdvancedProtectionTest.class.getClassLoader().getResourceAsStream(resource)) {
            assertNotNull(in, "找不到测试类字节码");
            original = in.readAllBytes();
        }
        TransformSpec spec = new TransformSpec(
                CryptoSupport.random(32), true, true, 2, true, Set.of(), new LinkedHashMap<>(),
                Set.of(), new LinkedHashMap<>());

        byte[] transformed = ClassShieldTransformer.transform(original, spec);

        ClassNode node = new ClassNode();
        new ClassReader(transformed).accept(node, 0);
        assertFalse(java.util.Arrays.equals(original, transformed));
        assertFalse(node.sourceFile != null && !node.sourceFile.isEmpty(), "SourceFile 必须被剥离");
        boolean sawOpaque = false;
        boolean sawReveal = false;
        for (MethodNode method : node.methods) {
            assertFalse(method.localVariables != null && !method.localVariables.isEmpty(),
                    "局部变量表必须被剥离：" + method.name);
            assertFalse(method.parameters != null && !method.parameters.isEmpty(),
                    "方法参数名必须被剥离：" + method.name);
            for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                assertFalse(insn instanceof LineNumberNode, "行号表必须被剥离");
                if (insn instanceof JumpInsnNode jump && jump.getOpcode() == Opcodes.IFEQ) {
                    sawOpaque = true;
                }
                if (insn instanceof MethodInsnNode call && call.owner.equals(ShieldFormat.STRINGS_CLASS)
                        && call.name.equals("reveal")) {
                    sawReveal = true;
                }
            }
        }
        assertTrue(sawOpaque, "控制流混淆必须插入不透明谓词跳转");
        assertTrue(sawReveal, "字符串常量必须改写为 ShieldStrings.reveal 调用");
    }
}
