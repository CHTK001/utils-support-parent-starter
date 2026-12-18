package com.chua.shield.support.pack;

import java.util.Map;
import java.util.Set;

/**
 * 单个 class 的改写参数与 VMP 产物出口。
 *
 * @param stringKey      字符串常量密钥
 * @param numberKey      数字常量异或密钥（16 字节；未启用数字混淆时可为 null）
 * @param obscureStrings 是否加密字符串常量（含 static final 字符串字段的 ConstantValue）
 * @param obscureNumbers 是否混淆 int/long 数字常量
 * @param controlFlow    是否插入不透明谓词控制流混淆
 * @param padding        方法入口空指令填充条数
 * @param stripDebug     是否丢弃 SourceFile/行号/局部变量表/方法参数名
 * @param vmpMethods     命中 VMP 规则的方法名集合（{@code *} 表示全部，不支持的指令 fail-closed）
 * @param vmpAll         自动把所有可编译的方法体转为 VMP 指令流（不支持的方法跳过、保留在 class 中）
 * @param vmBlobs        VMP 产物出口：VM 程序 id → 指令流字节
 */
public record TransformSpec(byte[] stringKey,
                            byte[] numberKey,
                            boolean obscureStrings,
                            boolean obscureNumbers,
                            boolean controlFlow,
                            int padding,
                            boolean stripDebug,
                            Set<String> vmpMethods,
                            boolean vmpAll,
                            Map<String, byte[]> vmBlobs) {
}
