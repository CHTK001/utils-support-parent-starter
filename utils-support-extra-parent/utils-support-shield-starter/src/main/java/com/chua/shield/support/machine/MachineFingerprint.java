package com.chua.shield.support.machine;

import com.chua.shield.support.crypto.CryptoSupport;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

/**
 * 机器指纹：把若干稳定标识各自做 SHA-256 后按名称排序，再整体做一次 SHA-256 得到 64 位十六进制标签。
 *
 * <p>许可证里只保存这个单向标签，不保存 MAC、主机名或 MachineGuid 原文，
 * 与「索引里不落真实指纹」的交付口径一致。</p>
 *
 * <p>参与计算的组件：</p>
 * <ul>
 *   <li>{@code os}：{@code os.name + "|" + os.arch}</li>
 *   <li>{@code host}：主机名</li>
 *   <li>{@code cpu}：{@code PROCESSOR_IDENTIFIER} 或 {@code /proc/cpuinfo} 的型号</li>
 *   <li>{@code machine-id}：Windows 注册表 MachineGuid，或 Linux {@code /etc/machine-id}</li>
 *   <li>{@code mac-0..n}：非回环、非虚拟网卡的硬件地址，按十六进制排序去重</li>
 * </ul>
 *
 * <p>取不到的组件直接跳过；标签是整张组件表的摘要，因此必须在目标机上采集。
 * 插拔网卡、改主机名都会改变标签，打包时可用多个 {@code --binding} 登记一组可接受标签。</p>
 */
public final class MachineFingerprint {

    /** 不绑定机器时使用的标签。 */
    public static final String PORTABLE = "portable";

    private static final int MAX_MACS = 8;

    private MachineFingerprint() {
    }

    /**
     * 采集本机组件，键为组件名，值为该组件原值的 SHA-256（十六进制）。
     */
    public static Map<String, String> components() {
        Map<String, String> components = new TreeMap<>();
        put(components, "os", System.getProperty("os.name", "?") + "|" + System.getProperty("os.arch", "?"));
        put(components, "host", hostName());
        put(components, "cpu", cpuModel());
        put(components, "machine-id", machineId());
        int index = 0;
        for (String mac : macAddresses()) {
            put(components, "mac-" + index, mac);
            index++;
        }
        return components;
    }

    /**
     * 本机指纹标签（64 位十六进制）。
     */
    public static String label() {
        return label(components());
    }

    /**
     * 获取当前电脑的指纹标签（{@link #label()} 的语义化入口）。
     *
     * <p>一机一包绑定流程：在目标机器执行 {@code ShieldTool fingerprint} 或调用本方法取得 64 位标签，
     * 打包时传给 {@code ShieldProtector#withBinding(String)} / {@code ShieldTool pack --binding}；
     * 也可直接调用 {@code ShieldProtector#withCurrentMachine()} 在目标机上当场绑定。</p>
     */
    public static String current() {
        return label();
    }

    /**
     * 由组件表计算标签：按名称排序后拼成 {@code name=hash} 行再取 SHA-256。
     */
    public static String label(Map<String, String> components) {
        StringBuilder canonical = new StringBuilder("chua-shield/fp/v1\n");
        new TreeMap<>(components).forEach((name, hash) ->
                canonical.append(name).append('=').append(hash).append('\n'));
        return CryptoSupport.hex(CryptoSupport.sha256(CryptoSupport.ascii(canonical.toString())));
    }

    /**
     * 供命令行诊断：逐行输出组件名与该组件原值的摘要。
     */
    public static String describe() {
        StringBuilder text = new StringBuilder();
        new TreeMap<>(components()).forEach((name, hash) ->
                text.append(name).append('=').append(hash).append(System.lineSeparator()));
        text.append("label=").append(label()).append(System.lineSeparator());
        return text.toString();
    }

    private static void put(Map<String, String> components, String name, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        components.put(name, CryptoSupport.hex(CryptoSupport.sha256(CryptoSupport.ascii(value.trim()))));
    }

    private static String hostName() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception ignored) {
            String env = System.getenv("COMPUTERNAME");
            if (env == null) {
                env = System.getenv("HOSTNAME");
            }
            return env;
        }
    }

    private static String cpuModel() {
        String env = System.getenv("PROCESSOR_IDENTIFIER");
        if (env != null && !env.isBlank()) {
            return env;
        }
        Path cpuinfo = Path.of("/proc/cpuinfo");
        if (Files.isReadable(cpuinfo)) {
            try (BufferedReader reader = Files.newBufferedReader(cpuinfo, StandardCharsets.UTF_8)) {
                String line;
                while ((line = reader.readLine()) != null) {
                    int colon = line.indexOf(':');
                    if (colon > 0 && line.substring(0, colon).trim().equals("model name")) {
                        return line.substring(colon + 1).trim();
                    }
                }
            } catch (Exception ignored) {
                // 容器或受限环境读不到就不参与指纹
            }
        }
        return null;
    }

    private static String machineId() {
        for (String path : new String[]{"/etc/machine-id", "/var/lib/dbus/machine-id"}) {
            Path file = Path.of(path);
            if (Files.isReadable(file)) {
                try {
                    String text = Files.readString(file, StandardCharsets.UTF_8).trim();
                    if (!text.isEmpty()) {
                        return text;
                    }
                } catch (Exception ignored) {
                    // 忽略，继续找下一个来源
                }
            }
        }
        String os = System.getProperty("os.name", "");
        if (os.toLowerCase().contains("win")) {
            return windowsMachineGuid();
        }
        return null;
    }

    private static String windowsMachineGuid() {
        Process process = null;
        try {
            process = new ProcessBuilder("reg", "query", "HKLM\\SOFTWARE\\Microsoft\\Cryptography", "/v", "MachineGuid")
                    .redirectErrorStream(true)
                    .start();
            boolean finished = process.waitFor(3, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return null;
            }
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                return parseRegistryValue(reader);
            }
        } catch (Exception ignored) {
            return null;
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    private static String parseRegistryValue(BufferedReader reader) throws Exception {
        String line;
        while ((line = reader.readLine()) != null) {
            if (!line.contains("MachineGuid")) {
                continue;
            }
            int start = line.indexOf("REG_SZ");
            if (start < 0) {
                continue;
            }
            String value = line.substring(start + "REG_SZ".length()).trim();
            if (!value.isEmpty()) {
                return value;
            }
        }
        return null;
    }

    private static List<String> macAddresses() {
        List<String> macs = new ArrayList<>();
        try {
            var interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface network = interfaces.nextElement();
                try {
                    if (network.isLoopback() || network.isVirtual() || !network.isUp()) {
                        continue;
                    }
                    byte[] hardware = network.getHardwareAddress();
                    if (hardware == null || hardware.length < 6 || isAllZero(hardware)) {
                        continue;
                    }
                    macs.add(CryptoSupport.hex(hardware));
                } catch (Exception ignored) {
                    // 单个网卡的属性读取失败不影响其它网卡
                }
            }
        } catch (Exception ignored) {
            // 无网络子系统时只用其它组件
        }
        List<String> distinct = new ArrayList<>(new LinkedHashSet<>(macs));
        Collections.sort(distinct);
        return distinct.size() > MAX_MACS ? distinct.subList(0, MAX_MACS) : distinct;
    }

    private static boolean isAllZero(byte[] data) {
        for (byte value : data) {
            if (value != 0) {
                return false;
            }
        }
        return true;
    }
}
