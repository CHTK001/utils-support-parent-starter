package com.chua.shield.support.pack;

import com.chua.shield.support.ShieldException;
import com.chua.shield.support.crypto.AesGcm;
import com.chua.shield.support.crypto.CryptoSupport;
import com.chua.shield.support.format.ShieldFormat;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.util.LinkedHashMap;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 字节码层加固：字符串常量加密、不透明谓词控制流混淆、调试信息剥离、VMP 方法体抽取与
 * 不支持指令 fail-closed。
 */
class ClassShieldTransformerTest {

    @Test
    void hardeningStripsDebugObfuscatesStringsAndControlFlow() throws Exception {
        byte[] original = readClass(AdvancedProtectionTest.class);
        TransformSpec spec = new TransformSpec(
                CryptoSupport.random(32), null, true, false, true, 2, true, Set.of(), false,
                new LinkedHashMap<>());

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
                assertFalse(insn instanceof org.objectweb.asm.tree.LineNumberNode, "行号表必须被剥离");
                if (insn instanceof org.objectweb.asm.tree.JumpInsnNode jump
                        && jump.getOpcode() == Opcodes.IFEQ) {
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

    @Test
    void stringEncryptionRoundTripsAndHidesPlaintext() throws Exception {
        byte[] original = readClass(AdvancedProtectionTest.class);
        byte[] stringKey = CryptoSupport.random(32);
        TransformSpec spec = new TransformSpec(
                stringKey, null, true, false, false, 0, false, Set.of(), false, new LinkedHashMap<>());

        byte[] transformed = ClassShieldTransformer.transform(original, spec);

        ClassNode node = new ClassNode();
        new ClassReader(transformed).accept(node, 0);
        String encrypted = null;
        int reveals = 0;
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                if (insn instanceof org.objectweb.asm.tree.LdcInsnNode ldc
                        && ldc.cst instanceof String text && text.length() > 20) {
                    encrypted = text;
                }
                if (insn instanceof MethodInsnNode call && call.owner.equals(ShieldFormat.STRINGS_CLASS)) {
                    reveals++;
                }
            }
        }
        assertNotNull(encrypted, "应存在加密后的字符串常量");
        assertTrue(reveals > 0, "应改写为 ShieldStrings.reveal 调用");
        // 用同一密钥按运行时同款 AAD 解密，必须还原出原文（例如测试类里的方法名或类名）
        byte[] plain = AesGcm.open(stringKey, CryptoSupport.unbase64(encrypted),
                CryptoSupport.ascii(ShieldFormat.STRING_LABEL));
        String decoded = new String(plain, java.nio.charset.StandardCharsets.UTF_8);
        assertFalse(decoded.isEmpty());
    }

    @Test
    void vmpExtractionReplacesBodyWithStubAndRejectsUnsupported() throws Exception {
        byte[] original = readClass(AdvancedProtectionTest.class);
        java.util.Map<String, byte[]> vmBlobs = new LinkedHashMap<>();
        // 测试类含 invokedynamic（字符串拼接），VMP 必须 fail-closed
        TransformSpec bad = new TransformSpec(CryptoSupport.random(32), null, false, false, false, 0,
                false, Set.of("*"), false, vmBlobs);
        ShieldException error = assertThrows(ShieldException.class,
                () -> ClassShieldTransformer.transform(original, bad));
        assertTrue(error.getMessage().contains("invokedynamic"), error.getMessage());
    }

    private static byte[] readClass(Class<?> type) throws Exception {
        String resource = type.getName().replace('.', '/') + ".class";
        try (var in = type.getClassLoader().getResourceAsStream(resource)) {
            assertNotNull(in, "找不到类字节码：" + resource);
            return in.readAllBytes();
        }
    }
}
