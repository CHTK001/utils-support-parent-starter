package com.chua.shield.support.spi.archive;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.shield.support.ShieldException;
import com.chua.shield.support.spi.ArchivePlan;
import com.chua.shield.support.spi.ShieldArchiveHandler;
import com.chua.shield.support.spi.ShieldEntry;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 普通可执行 jar 处理器：原样展开全部条目，真实主类取清单的 {@code Main-Class}。
 */
@Spi(value = "jar", order = 0)
public final class JarArchiveHandler implements ShieldArchiveHandler {

    @Override
    public String name() {
        return "jar";
    }

    @Override
    public boolean supports(Manifest manifest, Set<String> entryNames) {
        return true;
    }

    @Override
    public ArchivePlan plan(ZipFile archive, Manifest manifest) {
        if (manifest == null) {
            throw new ShieldException("输入 jar 缺少 MANIFEST");
        }
        String realMain = manifest.getMainAttributes().getValue(Attributes.Name.MAIN_CLASS);
        if (realMain == null || realMain.isBlank()) {
            throw new ShieldException("输入 jar 缺少 Main-Class，无法确定入口");
        }
        List<ShieldEntry> entries = new ArrayList<>();
        Enumeration<? extends ZipEntry> iterator = archive.entries();
        while (iterator.hasMoreElements()) {
            ZipEntry entry = iterator.nextElement();
            String name = entry.getName();
            if (entry.isDirectory()) {
                continue;
            }
            if (name.startsWith("META-INF/versions/")) {
                throw new ShieldException("不支持多版本（multi-release）jar，请先用普通 jar 打包");
            }
            try (InputStream in = archive.getInputStream(entry)) {
                entries.add(new ShieldEntry(name, in.readAllBytes()));
            } catch (IOException e) {
                throw new ShieldException("读取输入 jar 条目失败：" + name, e);
            }
        }
        return new ArchivePlan(realMain, entries);
    }
}
