/*
 * Decompiled with CFR 0.152.
 */
package com.chua.common.support.task.backup;

import com.chua.common.support.task.backup.DatabaseToolConfig;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

public final class NativeCommandRunner {
    private static final int MAX_ERROR_CHARS = 65536;

    private NativeCommandRunner() {
    }

    public static Path locate(String executable, DatabaseToolConfig toolConfig) {
        String path;
        if (executable == null || executable.isBlank()) {
            return null;
        }
        ArrayList<String> names = new ArrayList<String>();
        names.add(executable);
        if (NativeCommandRunner.isWindows()) {
            names.add(executable + ".exe");
        }
        if (toolConfig != null && toolConfig.getBinDir() != null && !toolConfig.getBinDir().isBlank()) {
            Path binDir = Path.of(toolConfig.getBinDir().trim(), new String[0]);
            for (String string : names) {
                Path candidate = binDir.resolve(string);
                if (Files.isRegularFile(candidate, new LinkOption[0]) && Files.isExecutable(candidate)) {
                    return candidate;
                }
                Path nested = binDir.resolve("bin").resolve(string);
                if (!Files.isRegularFile(nested, new LinkOption[0]) || !Files.isExecutable(nested)) {
                    continue;
                }
                return nested;
            }
        }
        if ((path = System.getenv("PATH")) == null || path.isBlank()) {
            return null;
        }
        for (String entry : path.split(File.pathSeparator)) {
            if (entry == null || entry.isBlank()) {
                continue;
            }
            for (String string : names) {
                Path candidate = Path.of(entry, new String[0]).resolve(string);
                if (!Files.isRegularFile(candidate, new LinkOption[0]) || !Files.isExecutable(candidate)) {
                    continue;
                }
                return candidate;
            }
        }
        return null;
    }

    public static Result run(List<String> command, Map<String, String> environment, Path stdoutFile, Path workingDir, long timeoutSeconds) throws IOException, InterruptedException {
        boolean finished;
        if (command == null || command.isEmpty()) {
            return new Result(-1, false, "命令不能为空");
        }
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.redirectOutput(stdoutFile.toFile());
        builder.redirectErrorStream(false);
        if (workingDir != null) {
            builder.directory(workingDir.toFile());
        }
        if (environment != null && !environment.isEmpty()) {
            builder.environment().putAll(environment);
        }
        Process process = builder.start();
        StringBuilder error = new StringBuilder();
        Thread errorReader = new Thread(() -> NativeCommandRunner.readTail(process.getErrorStream(), error), "db-backup-stderr");
        errorReader.setDaemon(true);
        errorReader.start();
        if (timeoutSeconds > 0L) {
            finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
        } else {
            process.waitFor();
            finished = true;
        }
        if (!finished) {
            NativeCommandRunner.terminate(process);
            return new Result(-1, true, "备份命令超时: " + String.join((CharSequence)" ", command));
        }
        try {
            errorReader.join(2000L);
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return new Result(process.exitValue(), false, error.toString().trim());
    }

    private static void terminate(Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }

    private static void readTail(InputStream stream, StringBuilder out) {
        try (InputStreamReader reader = new InputStreamReader(stream, StandardCharsets.UTF_8);){
            int read;
            char[] buffer = new char[4096];
            while ((read = reader.read(buffer)) >= 0) {
                out.append(buffer, 0, read);
                if (out.length() <= 131072) {
                    continue;
                }
                out.delete(0, out.length() - 65536);
            }
        }
        catch (IOException iOException) {
            // empty catch block
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    public record Result(int exitCode, boolean timedOut, String error) {
        public boolean success() {
            return !this.timedOut && this.exitCode == 0;
        }
    }
}

