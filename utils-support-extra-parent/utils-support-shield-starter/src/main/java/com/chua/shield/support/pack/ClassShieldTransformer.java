package com.chua.shield.support.pack;

import com.chua.shield.support.crypto.AesGcm;
import com.chua.shield.support.crypto.CryptoSupport;
import com.chua.shield.support.format.ShieldFormat;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.nio.charset.StandardCharsets;

/**
 * 字节码改写：字符串常量加密 + 无害指令填充。
 *
 * <p>两项改写都不改变栈形状与局部变量表：</p>
 * <ul>
 *   <li>字符串：{@code LDC "原文"} 替换为 {@code LDC "密文"; INVOKESTATIC ShieldStrings.reveal}，
 *       进栈 1 个 String、出栈 1 个 String，栈帧不变；</li>
 *   <li>填充：在方法入口插入 {@code ICONST_0; POP} 序列（等价的空操作），
 *       构造器不插入，避免动到未初始化的 this。</li>
 * </ul>
 *
 * <p>因此可以用 {@code COMPUTE_MAXS} 而不必重算 StackMapTable，也不会把可运行代码改坏。
 * 真正的控制流混淆（不透明谓词）需要重算栈帧并解析全部父类，属于独立工具的范畴，本模块不假装提供。</p>
 */
public final class ClassShieldTransformer {

    private static final byte[] STRING_AAD = CryptoSupport.ascii(ShieldFormat.STRING_LABEL);

    private ClassShieldTransformer() {
    }

    public static byte[] transform(byte[] classBytes, byte[] stringKey, boolean obscureStrings, int padding) {
        if (!obscureStrings && padding <= 0) {
            return classBytes;
        }
        ClassReader reader = new ClassReader(classBytes);
        if ("module-info".equals(reader.getClassName())) {
            return classBytes;
        }
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        ClassVisitor visitor = new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor,
                                             String signature, String[] exceptions) {
                MethodVisitor delegate = super.visitMethod(access, name, descriptor, signature, exceptions);
                if (delegate == null) {
                    return null;
                }
                return new MethodVisitor(Opcodes.ASM9, delegate) {
                    @Override
                    public void visitCode() {
                        super.visitCode();
                        if (padding > 0 && !"<init>".equals(name)) {
                            for (int i = 0; i < padding; i++) {
                                super.visitInsn(Opcodes.ICONST_0);
                                super.visitInsn(Opcodes.POP);
                            }
                        }
                    }

                    @Override
                    public void visitLdcInsn(Object value) {
                        if (obscureStrings && value instanceof String text && !text.isEmpty()) {
                            byte[] sealed = AesGcm.seal(stringKey, text.getBytes(StandardCharsets.UTF_8), STRING_AAD);
                            super.visitLdcInsn(CryptoSupport.base64(sealed));
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, ShieldFormat.STRINGS_CLASS, "reveal",
                                    "(Ljava/lang/String;)Ljava/lang/String;", false);
                            return;
                        }
                        super.visitLdcInsn(value);
                    }
                };
            }
        };
        reader.accept(visitor, 0);
        return writer.toByteArray();
    }
}
