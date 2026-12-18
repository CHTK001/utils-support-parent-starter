package com.chua.shield.support.pack;

import java.util.Map;
import java.util.Set;

/**
 * 单个 class 的改写参数与 VMP/原生方法产物出口。
 *
 * @param stringKey      字符串常量密钥
 * @param obscureStrings 是否加密字符串常量
 * @param controlFlow    是否插入不透明谓词控制流混淆
 * @param padding        方法入口空指令填充条数
 * @param stripDebug     是否丢弃 SourceFile/行号/局部变量表/方法参数名
 * @param vmpMethods     命中 VMP 规则的方法名集合（{@code *} 表示全部）
 * @param vmBlobs        VMP 产物出口：VM 程序 id → 指令流字节
 * @param nativeMethods  命中本地化编译（DLL/SO）规则的方法名集合
 * @param nativeSources  原生方法产物出口：id → C 源码
 */
public record TransformSpec(byte[] stringKey,
                            boolean obscureStrings,
                            boolean controlFlow,
                            int padding,
                            boolean stripDebug,
                            Set<String> vmpMethods,
                            Map<String, byte[]> vmBlobs,
                            Set<String> nativeMethods,
                            Map<String, String> nativeSources) {
}
