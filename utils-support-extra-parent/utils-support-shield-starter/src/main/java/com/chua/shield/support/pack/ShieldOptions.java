package com.chua.shield.support.pack;

import com.chua.shield.support.ShieldException;
import com.chua.shield.support.machine.MachineFingerprint;

import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 打包选项。
 *
 * <p>「一机一包」：{@code binding} 最多一个机器指纹标签；不填表示不绑定机器（{@code portable}）。
 * 需要给多台机器交付时分别打包，或在同机上用多个标签重新签发的方案由上层平台负责。</p>
 *
 * <p>推荐用 {@link ShieldProtector} 的链式初始化构造选项，{@link Builder} 供内部与高级用法使用。</p>
 */
public record ShieldOptions(String appId,
                            Path keyFile,
                            String binding,
                            long validityDays,
                            boolean obscureStrings,
                            boolean controlFlow,
                            boolean rename,
                            boolean stripDebug,
                            int padding,
                            boolean encryptResources,
                            Set<String> encryptSuffixes,
                            Set<String> vmpRules,
                            Set<String> nativeRules,
                            boolean nativeKey,
                            String keyHelper,
                            String mainClass,
                            boolean antiDebug) {

    /** 默认加密的资源后缀。 */
    public static final Set<String> DEFAULT_SUFFIXES = Set.of(
            ".yml", ".yaml", ".properties", ".xml", ".json", ".html", ".htm",
            ".css", ".js", ".txt", ".ftl", ".vm", ".sql", ".toml", ".conf", ".ini");

    /** 原生密钥进程的默认文件名。 */
    public static final String DEFAULT_KEY_HELPER = "shield-keyholder.exe";

    public ShieldOptions {
        if (appId == null || appId.isBlank()) {
            throw new IllegalArgumentException("appId 不能为空");
        }
        if (keyFile == null) {
            throw new IllegalArgumentException("缺少 Ed25519 密钥文件");
        }
        if (binding != null && !binding.isBlank()) {
            String value = binding.trim().toLowerCase(Locale.ROOT);
            if (!MachineFingerprint.PORTABLE.equals(value) && value.length() != 64) {
                throw new IllegalArgumentException("binding 必须是 64 位十六进制指纹或 portable");
            }
            binding = value;
        } else {
            binding = null;
        }
        if (validityDays < 0) {
            throw new IllegalArgumentException("validityDays 不能为负");
        }
        if (padding < 0 || padding > 64) {
            throw new IllegalArgumentException("padding 必须在 0..64");
        }
        encryptSuffixes = encryptSuffixes == null || encryptSuffixes.isEmpty()
                ? DEFAULT_SUFFIXES
                : Set.copyOf(encryptSuffixes.stream().map(s -> s.toLowerCase(Locale.ROOT)).toList());
        vmpRules = vmpRules == null ? Set.of() : Set.copyOf(vmpRules);
        nativeRules = nativeRules == null ? Set.of() : Set.copyOf(nativeRules);
        keyHelper = keyHelper == null || keyHelper.isBlank() ? DEFAULT_KEY_HELPER : keyHelper;
        mainClass = mainClass == null || mainClass.isBlank() ? null : mainClass.trim();
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * 实际写入许可证的绑定标签。
     */
    public String effectiveBinding() {
        return binding == null ? MachineFingerprint.PORTABLE : binding;
    }

    /**
     * 由当前选项派生一个 Builder，便于在既有配置上继续链式追加。
     */
    public Builder toBuilder() {
        return new Builder()
                .appId(appId)
                .keyFile(keyFile)
                .binding(binding)
                .validityDays(validityDays)
                .obscureStrings(obscureStrings)
                .controlFlow(controlFlow)
                .rename(rename)
                .stripDebug(stripDebug)
                .padding(padding)
                .encryptResources(encryptResources)
                .encryptSuffixes(encryptSuffixes)
                .vmpRules(vmpRules)
                .nativeRules(nativeRules)
                .nativeKey(nativeKey)
                .keyHelper(keyHelper)
                .mainClass(mainClass)
                .antiDebug(antiDebug);
    }

    /**
     * 打包选项构造器，命令行与宿主代码共用。
     */
    public static final class Builder {
        private String appId;
        private Path keyFile;
        private String binding;
        private long validityDays;
        private boolean obscureStrings;
        private boolean controlFlow;
        private boolean rename;
        private boolean stripDebug;
        private int padding;
        private boolean encryptResources = true;
        private Set<String> encryptSuffixes = DEFAULT_SUFFIXES;
        private Set<String> vmpRules = Set.of();
        private Set<String> nativeRules = Set.of();
        private boolean nativeKey;
        private String keyHelper = DEFAULT_KEY_HELPER;
        private String mainClass;
        private boolean antiDebug;

        public Builder appId(String value) {
            this.appId = value;
            return this;
        }

        public Builder keyFile(Path value) {
            this.keyFile = value;
            return this;
        }

        public Builder binding(String value) {
            this.binding = value;
            return this;
        }

        public Builder validityDays(long value) {
            this.validityDays = value;
            return this;
        }

        public Builder obscureStrings(boolean value) {
            this.obscureStrings = value;
            return this;
        }

        public Builder controlFlow(boolean value) {
            this.controlFlow = value;
            return this;
        }

        public Builder rename(boolean value) {
            this.rename = value;
            return this;
        }

        public Builder stripDebug(boolean value) {
            this.stripDebug = value;
            return this;
        }

        public Builder padding(int value) {
            this.padding = value;
            return this;
        }

        public Builder encryptResources(boolean value) {
            this.encryptResources = value;
            return this;
        }

        public Builder encryptSuffixes(Set<String> value) {
            this.encryptSuffixes = value == null ? DEFAULT_SUFFIXES : value;
            return this;
        }

        /**
         * VMP 虚拟化规则，形如 {@code com.demo.Hello#secret} 或 {@code com.demo.Hello#*}。
         */
        public Builder vmpRules(Set<String> value) {
            this.vmpRules = value == null ? Set.of() : new LinkedHashSet<>(value);
            return this;
        }

        public Builder vmpRule(String value) {
            if (value != null && !value.isBlank()) {
                Set<String> rules = new LinkedHashSet<>(this.vmpRules);
                rules.add(value.trim());
                this.vmpRules = rules;
            }
            return this;
        }

        /**
         * 本地化编译（转 DLL/SO/DYLIB）规则，形如 {@code com.demo.Calc#compute}，仅支持 static 标量方法。
         */
        public Builder nativeRules(Set<String> value) {
            this.nativeRules = value == null ? Set.of() : new LinkedHashSet<>(value);
            return this;
        }

        public Builder nativeRule(String value) {
            if (value != null && !value.isBlank()) {
                Set<String> rules = new LinkedHashSet<>(this.nativeRules);
                rules.add(value.trim());
                this.nativeRules = rules;
            }
            return this;
        }

        /**
         * 使用原生密钥进程（{@code shield-keyholder}）持有主密钥，JVM 堆内不驻留主密钥。
         */
        public Builder nativeKey(boolean value) {
            this.nativeKey = value;
            return this;
        }

        /**
         * 原生密钥进程文件名（相对受保护 jar 同目录，或绝对路径）。
         */
        public Builder keyHelper(String value) {
            this.keyHelper = value;
            return this;
        }

        /**
         * 显式指定主类（覆盖归档布局推断的 Main-Class/Start-Class；普通库 jar / WAR 等没有主类的输入用）。
         */
        public Builder mainClass(String value) {
            this.mainClass = value;
            return this;
        }

        /**
         * 反调试/反 Attach：启动时拒绝 Java Agent/JDWP 参数，并自动以 {@code -XX:+DisableAttachMechanism} 重新拉起自身。
         */
        public Builder antiDebug(boolean value) {
            this.antiDebug = value;
            return this;
        }

        public ShieldOptions build() {
            if (appId == null || appId.isBlank()) {
                throw new ShieldException("appId 不能为空");
            }
            if (keyFile == null) {
                throw new ShieldException("缺少 Ed25519 密钥文件");
            }
            return new ShieldOptions(appId, keyFile, binding, validityDays,
                    obscureStrings, controlFlow, rename, stripDebug, padding,
                    encryptResources, encryptSuffixes, vmpRules, nativeRules, nativeKey, keyHelper,
                    mainClass, antiDebug);
        }
    }

    /**
     * 打包统计。
     */
    public record Result(Path output,
                         String handler,
                         int encryptedClasses,
                         int plaintextClasses,
                         int encryptedResources,
                         int plaintextResources,
                         int vmpMethods,
                         int nativeMethods,
                         int renamedClasses,
                         String binding,
                         String keyProvider) {

        public List<String> summary() {
            return List.of(
                    "output=" + output,
                    "handler=" + handler,
                    "binding=" + binding,
                    "keyProvider=" + keyProvider,
                    "classes: encrypted=" + encryptedClasses + ", plaintext=" + plaintextClasses
                            + ", renamed=" + renamedClasses,
                    "methods: vmp=" + vmpMethods + ", native=" + nativeMethods,
                    "resources: encrypted=" + encryptedResources + ", plaintext=" + plaintextResources);
        }
    }
}
