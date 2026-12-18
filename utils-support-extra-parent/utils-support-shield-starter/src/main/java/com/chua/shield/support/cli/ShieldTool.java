package com.chua.shield.support.cli;

import com.chua.shield.support.ShieldException;
import com.chua.shield.support.format.ShieldFormat;
import com.chua.shield.support.license.LicenseCodec;
import com.chua.shield.support.license.LicenseKeyFiles;
import com.chua.shield.support.license.LicensePayload;
import com.chua.shield.support.machine.MachineFingerprint;
import com.chua.shield.support.pack.JarShieldPackager;
import com.chua.shield.support.pack.ShieldOptions;
import com.chua.shield.support.spi.ShieldArchiveHandler;
import com.chua.shield.support.spi.ShieldFileProcessor;
import com.chua.shield.support.spi.ShieldProcessors;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;

/**
 * 构建期命令行：生成密钥、采集指纹、打包、检查保护包。
 *
 * <pre>
 * keygen      --out &lt;file&gt;
 * fingerprint
 * pack        --in &lt;app.jar&gt; --out &lt;app-shield.jar&gt; --key &lt;key-file&gt; --app-id &lt;id&gt;
 *             [--binding &lt;64-hex|portable&gt;] [--days N] [--strings] [--padding N] [--no-resources]
 * inspect     --jar &lt;app-shield.jar&gt;
 * </pre>
 */
public final class ShieldTool {

    private ShieldTool() {
    }

    public static void main(String[] args) {
        try {
            if (args.length == 0 || "help".equalsIgnoreCase(args[0]) || "-h".equals(args[0])) {
                usage();
                System.exit(args.length == 0 ? 2 : 0);
            }
            String command = args[0].toLowerCase(Locale.ROOT);
            switch (command) {
                case "keygen" -> keygen(args);
                case "fingerprint" -> fingerprint();
                case "pack" -> pack(args);
                case "inspect" -> inspect(args);
                case "spi" -> spi();
                case "detect" -> detect(args);
                default -> {
                    usage();
                    System.exit(2);
                }
            }
        } catch (ShieldException e) {
            System.err.println("[shield] " + e.getMessage());
            System.exit(1);
        } catch (Exception e) {
            System.err.println("[shield] failed: " + e);
            System.exit(1);
        }
    }

    private static void keygen(String[] args) {
        Path out = Path.of(opt(args, "--out", "shield-key.txt"));
        LicenseKeyFiles.write(out, LicenseKeyFiles.generate());
        System.out.println("private/public key written to " + out.toAbsolutePath());
        System.out.println("keep the file secret; only the public half travels inside the jar");
    }

    private static void fingerprint() {
        System.out.print(MachineFingerprint.describe());
        System.out.println("bind with: --binding " + MachineFingerprint.label());
    }

    private static void pack(String[] args) {
        String in = opt(args, "--in", null);
        String out = opt(args, "--out", null);
        String key = opt(args, "--key", null);
        String appId = opt(args, "--app-id", null);
        if (in == null || out == null || key == null || appId == null) {
            usage();
            System.exit(2);
            return;
        }
        String binding = opt(args, "--binding", null);
        if ("portable".equalsIgnoreCase(binding)) {
            binding = null;
        }
        long days = Long.parseLong(opt(args, "--days", "0"));
        int padding = Integer.parseInt(opt(args, "--padding", "0"));
        boolean strings = has(args, "--strings") || has(args, "--all");
        boolean controlFlow = has(args, "--control-flow") || has(args, "--all");
        boolean rename = has(args, "--rename") || has(args, "--all");
        boolean renameMembers = has(args, "--rename-members") || has(args, "--all");
        boolean stripDebug = has(args, "--strip-debug") || has(args, "--all");
        boolean obscureNumbers = has(args, "--obscure-numbers") || has(args, "--numbers") || has(args, "--all");
        boolean vmpAll = has(args, "--vmp-all") || has(args, "--all");
        boolean nativeKey = has(args, "--native-key");
        boolean antiDebug = has(args, "--anti-debug") || has(args, "--all");
        boolean resources = !has(args, "--no-resources");
        String vmp = opt(args, "--vmp", null);
        Set<String> vmpRules = vmp == null || vmp.isBlank()
                ? Set.of()
                : Set.of(vmp.split(","));
        Set<String> suffixes = ShieldOptions.DEFAULT_SUFFIXES;

        ShieldOptions options = ShieldOptions.builder()
                .appId(appId)
                .keyFile(Path.of(key))
                .binding(binding)
                .validityDays(days)
                .obscureStrings(strings)
                .obscureNumbers(obscureNumbers)
                .controlFlow(controlFlow)
                .rename(rename)
                .renameMembers(renameMembers)
                .stripDebug(stripDebug)
                .padding(padding)
                .encryptResources(resources)
                .encryptSuffixes(suffixes)
                .vmpRules(vmpRules)
                .vmpAll(vmpAll)
                .nativeKey(nativeKey)
                .keyHelper(opt(args, "--key-helper", ShieldOptions.DEFAULT_KEY_HELPER))
                .mainClass(opt(args, "--main", null))
                .antiDebug(antiDebug)
                .build();
        ShieldOptions.Result result = JarShieldPackager.pack(Path.of(in), Path.of(out), options);
        for (String line : result.summary()) {
            System.out.println(line);
        }
    }

    private static void inspect(String[] args) throws Exception {
        String jarPath = opt(args, "--jar", null);
        if (jarPath == null) {
            usage();
            System.exit(2);
            return;
        }
        Path jar = Path.of(jarPath).toAbsolutePath();
        if (!Files.isRegularFile(jar)) {
            throw new ShieldException("jar not found: " + jar);
        }
        try (JarFile file = new JarFile(jar.toFile())) {
            Manifest manifest = file.getManifest();
            if (manifest == null) {
                throw new ShieldException("no MANIFEST: " + jar);
            }
            var attributes = manifest.getMainAttributes();
            System.out.println("format=" + attributes.getValue(ShieldFormat.ATTR_FORMAT));
            System.out.println("appId=" + attributes.getValue(ShieldFormat.ATTR_APP_ID));
            String realMain = attributes.getValue(ShieldFormat.ATTR_MAIN);
            byte[] sealedMain = ShieldFormat.readEntry(file, ShieldFormat.MAIN_ENTRY);
            if (sealedMain != null) {
                try (com.chua.shield.support.runtime.ShieldGuard guard =
                             com.chua.shield.support.runtime.ShieldGuard.open(jar)) {
                    byte[] plainMain = guard.decrypt(ShieldFormat.MAIN_LABEL, sealedMain);
                    try {
                        realMain = new String(plainMain, java.nio.charset.StandardCharsets.UTF_8).trim();
                    } finally {
                        com.chua.shield.support.crypto.CryptoSupport.zeroize(plainMain);
                    }
                } catch (RuntimeException e) {
                    realMain = "(encrypted)";
                }
            }
            System.out.println("realMain=" + realMain);
            System.out.println("keyProvider=" + attributes.getValue(ShieldFormat.ATTR_KEY_PROVIDER));
            String helper = attributes.getValue(ShieldFormat.ATTR_KEY_HELPER);
            if (helper != null) {
                System.out.println("keyHelper=" + helper);
            }
            if (!ShieldFormat.VERSION.equals(attributes.getValue(ShieldFormat.ATTR_FORMAT))) {
                System.out.println("not a chua-shield package");
                return;
            }
            int encryptedClasses = 0;
            int encryptedResources = 0;
            int plaintextClasses = 0;
            long encryptedBytes = 0;
            Enumeration<? extends ZipEntry> entries = file.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (name.startsWith("META-INF/shield/c/")) {
                    encryptedClasses++;
                    encryptedBytes += entry.getSize();
                } else if (name.startsWith("META-INF/shield/r/")) {
                    encryptedResources++;
                } else if (entry.getName().endsWith(".class")) {
                    plaintextClasses++;
                }
            }
            System.out.println("classes: encrypted=" + encryptedClasses + ", plaintext=" + plaintextClasses);
            System.out.println("resources: encrypted=" + encryptedResources);
            System.out.println("cipherBytes=" + encryptedBytes);
            byte[] license = ShieldFormat.readEntry(file, ShieldFormat.LICENSE_ENTRY);
            if (license != null) {
                LicenseCodec.Verified verified = LicenseCodec.verify(license);
                LicensePayload payload = verified.payload();
                System.out.println("license.appId=" + payload.appId());
                System.out.println("license.issuedAt=" + Instant.ofEpochMilli(payload.issuedAt()));
                System.out.println("license.notAfter=" + (payload.notAfter() == 0
                        ? "never" : Instant.ofEpochMilli(payload.notAfter()).toString()));
                System.out.println("license.bindings=" + String.join(",", payload.bindings()));
            }
            byte[] keyBox = ShieldFormat.readEntry(file, ShieldFormat.KEY_ENTRY);
            System.out.println("keyBox=" + (keyBox == null ? "missing" : keyBox.length + " bytes"));
        }
    }

    private static void detect(String[] args) {
        String in = opt(args, "--in", null);
        if (in == null) {
            usage();
            System.exit(2);
            return;
        }
        System.out.println("input=" + Path.of(in).toAbsolutePath());
        System.out.println("handler=" + ShieldProcessors.detect(Path.of(in)));
        System.out.println("handlers=" + ShieldProcessors.archiveHandlers().stream()
                .map(h -> h.name() + "(" + h.order() + ")").toList());
    }

    private static void spi() {
        System.out.println("archive handlers (order desc):");
        for (ShieldArchiveHandler handler : ShieldProcessors.archiveHandlers()) {
            System.out.println("  " + handler.name() + " order=" + handler.order());
        }
        System.out.println("file processors:");
        for (ShieldFileProcessor processor : ShieldProcessors.fileProcessors().values()) {
            System.out.println("  " + processor.name() + " suffixes=" + processor.suffixes()
                    + " sensitive=" + processor.sensitive());
        }
    }

    private static String opt(String[] args, String name, String defaultValue) {
        for (int i = 0; i < args.length - 1; i++) {
            if (name.equalsIgnoreCase(args[i])) {
                return args[i + 1];
            }
        }
        return defaultValue;
    }

    private static boolean has(String[] args, String name) {
        for (String arg : args) {
            if (name.equalsIgnoreCase(arg)) {
                return true;
            }
        }
        return false;
    }

    private static void usage() {
        List<String> lines = new ArrayList<>();
        lines.add("chua-shield - jar protection");
        lines.add("  keygen      --out <key-file>");
        lines.add("  fingerprint");
        lines.add("  pack        --in <app.jar> --out <app-shield.jar> --key <key-file> --app-id <id>");
        lines.add("              [--binding <64-hex|portable>] [--days N] [--strings] [--numbers] [--control-flow]");
        lines.add("              [--rename] [--rename-members] [--strip-debug] [--padding N] [--vmp <class#method,...>] [--vmp-all]");
        lines.add("              [--native-key] [--key-helper <file>] [--main <class>] [--anti-debug] [--no-resources] | --all");
        lines.add("  inspect     --jar <app-shield.jar>");
        lines.add("  detect      --in <file-or-dir>       auto-detect archive SPI handler by file content");
        lines.add("  spi");
        lines.forEach(System.out::println);
    }
}
