package com.chua.shield.support.pack;

import com.chua.shield.support.ShieldException;
import com.chua.shield.support.machine.MachineFingerprint;

import java.nio.file.Path;
import java.util.Set;

/**
 * 链式初始化入口：把打包选项、输入输出与全部保护能力串成一条链。
 *
 * <pre>{@code
 * ShieldOptions.Result result = ShieldProtector.of(Path.of("app.jar"))
 *         .withKeyFile(Path.of("shield-key.txt"))
 *         .withAppId("demo-app")
 *         .withPortable()
 *         .withDefaultHardening()
 *         .withVmpRule("demo.Hello#secret")
 *         .pack(Path.of("app-shield.jar"));
 * }</pre>
 *
 * <p>{@link #withDefaultHardening()} 一次性打开字符串加密、控制流混淆、重命名、调试信息剥离与入口填充；
 * 原生密钥进程用 {@link #withNativeKey()} 打开，需把 {@code shield-keyholder} 放到受保护 jar 同目录。</p>
 */
public final class ShieldProtector {

    private final ShieldOptions.Builder options = ShieldOptions.builder();
    private Path input;
    private Path output;

    private ShieldProtector() {
    }

    /** 创建空的链式打包器，稍后必须调用 {@link #withInput(Path)}。 */
    public static ShieldProtector builder() {
        return new ShieldProtector();
    }

    /**
     * 获取当前电脑的指纹标签（64 位十六进制）。
     *
     * <p>绑定到当前机器：{@code withCurrentMachine()}；绑定到远端目标机：先在目标机运行
     * {@code ShieldTool fingerprint}（或调用本方法）拿到标签，再 {@code withBinding(标签)}。</p>
     */
    public static String currentMachineFingerprint() {
        return MachineFingerprint.current();
    }

    /** 以输入 jar 起步。 */
    public static ShieldProtector of(Path input) {
        return new ShieldProtector().withInput(input);
    }

    public ShieldProtector withInput(Path value) {
        this.input = value;
        return this;
    }

    public ShieldProtector withOutput(Path value) {
        this.output = value;
        return this;
    }

    public ShieldProtector withAppId(String value) {
        options.appId(value);
        return this;
    }

    public ShieldProtector withKeyFile(Path value) {
        options.keyFile(value);
        return this;
    }

    /** 绑定当前机器的指纹（一机一包）。 */
    public ShieldProtector withCurrentMachine() {
        options.binding(MachineFingerprint.label());
        return this;
    }

    /** 绑定指定 64 位指纹标签。 */
    public ShieldProtector withBinding(String value) {
        options.binding(value);
        return this;
    }

    /** 不绑定机器。 */
    public ShieldProtector withPortable() {
        options.binding(MachineFingerprint.PORTABLE);
        return this;
    }

    public ShieldProtector withValidityDays(long value) {
        options.validityDays(value);
        return this;
    }

    public ShieldProtector withObscureStrings(boolean value) {
        options.obscureStrings(value);
        return this;
    }

    /** 数字常量混淆：int/long 常量异或随机密钥后写回字节码，运行时由 ShieldNumbers 还原。 */
    public ShieldProtector withObscureNumbers(boolean value) {
        options.obscureNumbers(value);
        return this;
    }

    public ShieldProtector withObscureNumbers() {
        options.obscureNumbers(true);
        return this;
    }

    /** 成员名混淆：重命名被混淆类中的 private 方法与 private 字段。 */
    public ShieldProtector withRenameMembers(boolean value) {
        options.renameMembers(value);
        return this;
    }

    public ShieldProtector withRenameMembers() {
        options.renameMembers(true);
        return this;
    }

    public ShieldProtector withControlFlow(boolean value) {
        options.controlFlow(value);
        return this;
    }

    public ShieldProtector withRename(boolean value) {
        options.rename(value);
        return this;
    }

    public ShieldProtector withStripDebug(boolean value) {
        options.stripDebug(value);
        return this;
    }

    public ShieldProtector withPadding(int value) {
        options.padding(value);
        return this;
    }

    public ShieldProtector withEncryptResources(boolean value) {
        options.encryptResources(value);
        return this;
    }

    public ShieldProtector withEncryptSuffixes(Set<String> value) {
        options.encryptSuffixes(value);
        return this;
    }

    public ShieldProtector withVmpRules(Set<String> value) {
        options.vmpRules(value);
        return this;
    }

    public ShieldProtector withVmpRule(String value) {
        options.vmpRule(value);
        return this;
    }

    /**
     * 自动 VMP：把所有可编译的方法体转为自定义指令流（不支持的指令自动跳过），
     * 与原生 DLL/SO 相比跨平台且无需本机编译器。
     */
    public ShieldProtector withVmpAll(boolean value) {
        options.vmpAll(value);
        return this;
    }

    public ShieldProtector withVmpAll() {
        options.vmpAll(true);
        return this;
    }

    public ShieldProtector withNativeKey(boolean value) {
        options.nativeKey(value);
        return this;
    }

    public ShieldProtector withNativeKey() {
        options.nativeKey(true);
        return this;
    }

    public ShieldProtector withKeyHelper(String value) {
        options.keyHelper(value);
        return this;
    }

    /**
     * 反调试/反 Attach：启动时拒绝 Java Agent/JDWP 参数，并自动以 {@code -XX:+DisableAttachMechanism} 重新拉起自身。
     */
    public ShieldProtector withAntiDebug(boolean value) {
        options.antiDebug(value);
        return this;
    }

    public ShieldProtector withAntiDebug() {
        options.antiDebug(true);
        return this;
    }

    /**
     * 显式指定主类（普通库 jar / WAR / 解包目录等没有 Main-Class 的输入使用；
     * 不指定时可由 {@code java -jar app-shield.jar <主类>} 在运行时给出）。
     */
    public ShieldProtector withMainClass(String value) {
        options.mainClass(value);
        return this;
    }

    /**
     * 一键打开全部防护：字符串加密、控制流混淆、重命名、调试信息剥离、入口填充 2 条。
     */
    public ShieldProtector withDefaultHardening() {
        return withObscureStrings(true)
                .withObscureNumbers(true)
                .withControlFlow(true)
                .withRename(true)
                .withStripDebug(true)
                .withPadding(2);
    }

    /**
     * 一键打开全部纯 Java 防护：默认加固 + 成员名混淆 + 反调试/反 Attach。
     * 原生密钥进程（Windows/Linux 需各自的 shield-keyholder 可执行文件）需显式 {@link #withNativeKey()}。
     */
    public ShieldProtector withFullProtection() {
        return withDefaultHardening().withRenameMembers().withVmpAll().withAntiDebug();
    }

    public ShieldOptions options() {
        return options.build();
    }

    /**
     * 使用链上配置的输入与输出执行打包。
     */
    public ShieldOptions.Result pack() {
        if (input == null || output == null) {
            throw new ShieldException("缺少输入或输出 jar（withInput / withOutput）");
        }
        return pack(output);
    }

    /**
     * 指定输出路径执行打包。
     */
    public ShieldOptions.Result pack(Path target) {
        if (input == null) {
            throw new ShieldException("缺少输入 jar（withInput）");
        }
        return JarShieldPackager.pack(input, target, options.build());
    }
}
