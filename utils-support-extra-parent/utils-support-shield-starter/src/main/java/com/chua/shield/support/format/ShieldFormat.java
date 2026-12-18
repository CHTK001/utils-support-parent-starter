package com.chua.shield.support.format;

import com.chua.shield.support.ShieldException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.jar.JarFile;

/**
 * 保护包的磁盘布局与清单约定，是打包器与引导器之间唯一的契约。
 *
 * <pre>
 * META-INF/MANIFEST.MF            Main-Class = 引导类（真实主类不在清单中明文出现，见 main.bin）
 * META-INF/shield/license.bin     Ed25519 许可证（内嵌公钥 + 签名 + 载荷）
 * META-INF/shield/key.bin         被许可证与机器指纹共同派生密钥包裹的主密钥
 * META-INF/shield/c/&lt;sha256(name)&gt;.bin   加密后的 class
 * META-INF/shield/r/&lt;sha256(name)&gt;.bin   加密后的资源
 * com/chua/shield/support/**      引导与密码学实现，保持明文
 * </pre>
 *
 * <p>条目名只保存类名/资源名的 SHA-256，jar 目录列表里看不到原始名称。</p>
 */
public final class ShieldFormat {

    /** 清单中的格式标识。 */
    public static final String ATTR_FORMAT = "Shield-Format";

    /** 清单中的真实主类。 */
    public static final String ATTR_MAIN = "Shield-Real-Main";

    /** 清单中的应用标识，必须与许可证内的 appId 一致。 */
    public static final String ATTR_APP_ID = "Shield-App-Id";

    /** 清单中的运行时密钥提供者：{@code java}（默认）或 {@code native}。 */
    public static final String ATTR_KEY_PROVIDER = "Shield-Key-Provider";

    /** 原生密钥进程文件名（相对 jar 同目录，或绝对路径）。 */
    public static final String ATTR_KEY_HELPER = "Shield-Key-Helper";

    /** 反调试/反 Attach 开关：true 时启动期禁止 Java Agent 注入并自动带上 -XX:+DisableAttachMechanism。 */
    public static final String ATTR_ANTI_DEBUG = "Shield-Anti-Debug";

    /** 原生密钥进程默认文件名。 */
    public static final String DEFAULT_KEY_HELPER = "shield-keyholder.exe";

    /** 当前格式版本。 */
    public static final String VERSION = "CHUA-SHIELD/1";

    /** 引导类，也是受保护 jar 的 Main-Class。 */
    public static final String BOOTSTRAP_CLASS = "com.chua.shield.support.runtime.ShieldBootstrap";

    /** 字符串常量解密入口（被改写后的字节码直接调用）。 */
    public static final String STRINGS_CLASS = "com/chua/shield/support/runtime/ShieldStrings";

    /** 字符串常量密钥的派生标签。 */
    public static final String STRING_LABEL = "strings";

    public static final String LICENSE_ENTRY = "META-INF/shield/license.bin";
    public static final String KEY_ENTRY = "META-INF/shield/key.bin";
    public static final String RESOURCE_INDEX_ENTRY = "META-INF/shield/res.idx";
    public static final String MAIN_ENTRY = "META-INF/shield/main.bin";
    public static final String FLAGS_ENTRY = "META-INF/shield/flags.bin";
    public static final String NUMBER_ENTRY = "META-INF/shield/num.bin";

    /** 加密资源索引的派生标签。 */
    public static final String RESOURCE_INDEX_LABEL = "resource-index";

    /** 真实主类条目的派生标签。 */
    public static final String MAIN_LABEL = "meta:main";

    /** 保护包安全标志条目的派生标签。 */
    public static final String FLAGS_LABEL = "meta:flags";

    /** 数字常量混淆密钥条目的派生标签。 */
    public static final String NUMBER_LABEL = "numbers";

    private static final String CLASS_PREFIX = "META-INF/shield/c/";
    private static final String RESOURCE_PREFIX = "META-INF/shield/r/";

    /**
     * 运行时必需、必须保持明文的包前缀。这些类只用 JDK 实现校验与解密，不含业务代码。
     */
    private static final List<String> PLAINTEXT_PREFIXES = List.of(
            "com/chua/shield/support/runtime/",
            "com/chua/shield/support/crypto/",
            "com/chua/shield/support/machine/",
            "com/chua/shield/support/license/",
            "com/chua/shield/support/format/");

    /**
     * 根包下的异常类型是引导期唯一会被抛出的类型，单独放行。
     */
    private static final Set<String> PLAINTEXT_CLASSES = Set.of(
            "com/chua/shield/support/ShieldException.class");

    private ShieldFormat() {
    }

    public static String classEntry(String className) {
        return CLASS_PREFIX + entryName(className);
    }

    public static String resourceEntry(String resourceName) {
        return RESOURCE_PREFIX + entryName(resourceName);
    }

    /**
     * 类名/资源名统一按 UTF-8 做 SHA-256，条目名不含原始名。
     */
    private static String entryName(String name) {
        return com.chua.shield.support.crypto.CryptoSupport.hex(
                com.chua.shield.support.crypto.CryptoSupport.sha256(name.getBytes(StandardCharsets.UTF_8))) + ".bin";
    }

    /**
     * 判断某个 class 是否保持明文（引导与密码学实现）。
     *
     * @param classEntryName 形如 {@code com/chua/x/Y.class}
     */
    public static boolean isPlaintextClass(String classEntryName) {
        if (PLAINTEXT_CLASSES.contains(classEntryName)) {
            return true;
        }
        for (String prefix : PLAINTEXT_PREFIXES) {
            if (classEntryName.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 加密资源时跳过的目录：清单、服务索引、多版本目录由 JVM 与框架直接读取，加密后不可用。
     */
    public static boolean isPlaintextResource(String resourceName) {
        String upper = resourceName.toUpperCase(Locale.ROOT);
        return upper.startsWith("META-INF/");
    }

    /**
     * 从 jar 里读取条目，不存在返回 {@code null}。
     */
    public static byte[] readEntry(JarFile jar, String name) throws IOException {
        var entry = jar.getJarEntry(name);
        if (entry == null) {
            return null;
        }
        try (InputStream in = jar.getInputStream(entry)) {
            return in.readAllBytes();
        }
    }

    public static byte[] requireEntry(JarFile jar, String name) throws IOException {
        byte[] data = readEntry(jar, name);
        if (data == null) {
            throw new ShieldException("受保护程序已损坏：缺少 " + name);
        }
        return data;
    }
}
