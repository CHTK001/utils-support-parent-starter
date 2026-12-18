package com.chua.shield.support.pack;

import com.chua.shield.support.ShieldException;
import com.chua.shield.support.machine.MachineFingerprint;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 打包选项。
 *
 * <p>「一机一包」：{@code binding} 最多一个机器指纹标签；不填表示不绑定机器（{@code portable}）。
 * 需要给多台机器交付时分别打包，或在同机上用多个标签重新签发的方案由上层平台负责。</p>
 */
public record ShieldOptions(String appId,
                            Path keyFile,
                            String binding,
                            long validityDays,
                            boolean obscureStrings,
                            int padding,
                            boolean encryptResources,
                            Set<String> encryptSuffixes) {

    /** 默认加密的资源后缀。 */
    public static final Set<String> DEFAULT_SUFFIXES = Set.of(
            ".yml", ".yaml", ".properties", ".xml", ".json", ".html", ".htm",
            ".css", ".js", ".txt", ".ftl", ".vm", ".sql", ".toml", ".conf", ".ini");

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
     * 打包选项构造器，命令行与宿主代码共用。
     */
    public static final class Builder {
        private String appId;
        private Path keyFile;
        private String binding;
        private long validityDays;
        private boolean obscureStrings;
        private int padding;
        private boolean encryptResources = true;
        private Set<String> encryptSuffixes = DEFAULT_SUFFIXES;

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

        public ShieldOptions build() {
            return new ShieldOptions(appId, keyFile, binding, validityDays,
                    obscureStrings, padding, encryptResources, encryptSuffixes);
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
                         String binding) {

        public List<String> summary() {
            return List.of(
                    "output=" + output,
                    "handler=" + handler,
                    "binding=" + binding,
                    "classes: encrypted=" + encryptedClasses + ", plaintext=" + plaintextClasses,
                    "resources: encrypted=" + encryptedResources + ", plaintext=" + plaintextResources);
        }
    }
}
