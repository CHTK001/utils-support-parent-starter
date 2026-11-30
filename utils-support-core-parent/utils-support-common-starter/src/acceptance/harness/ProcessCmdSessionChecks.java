package com.chua.common.support.lang.cmd;

import java.io.File;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 命令会话能力验收：真实拉起本机进程，覆盖启动/等待分离、实时推送、有界回放、
 * 幂等关闭、超时自动关闭、按标识关闭与注册表淘汰。
 *
 * <p>不作为进程树清理能力的证据：{@link ProcessCmdExecutor#supportsTreeTermination()}
 * 返回 {@code false}，孙进程不在保证范围内。</p>
 *
 * <p>运行方式（工作目录为本模块根目录）：</p>
 * <pre>{@code
 * javac -encoding UTF-8 -cp target/classes -d target/acceptance src/acceptance/harness/ProcessCmdSessionChecks.java
 * java -cp target/classes;target/acceptance com.chua.common.support.lang.cmd.ProcessCmdSessionChecks
 * }</pre>
 *
 * @author CH
 * @since 2026/11/30
 */
public final class ProcessCmdSessionChecks {

    /**
     * 失败断言名称。
     */
    private static final List<String> FAILURES = new ArrayList<>();

    /**
     * 断言总数。
     */
    private static int checks;

    private ProcessCmdSessionChecks() {
    }

    /**
     * 验收入口。
     *
     * @param args 未使用
     * @throws Exception 验收过程中的意外异常
     */
    public static void main(String[] args) throws Exception {
        String segment = args.length > 0 ? args[0] : "all";
        System.out.println("SEGMENT=" + segment);
        ProcessCmdExecutor executor = new ProcessCmdExecutor();
        try {
            phase("capability", "core", segment, () -> capability(executor));
            phase("normalExit", "core", segment, () -> normalExit(executor));
            phase("streaming", "core", segment, () -> streaming(executor));
            phase("boundedReplay", "core", segment, () -> boundedReplay(executor));
            phase("stdin", "core", segment, () -> stdin(executor));
            phase("closeIdempotent", "core", segment, () -> closeIdempotent(executor));
            phase("treeTermination", "core", segment, () -> treeTermination(executor));
            phase("completionAndTimeout", "core", segment, () -> completionAndTimeout(executor));
            phase("closeById", "core", segment, () -> closeById(executor));
            phase("registryEviction", "core", segment, () -> registryEviction(executor));
            phase("executeSugar", "core", segment, () -> executeSugar(executor));
            phase("streamSeparation", "io", segment, () -> streamSeparation(executor));
            phase("controlCharacters", "io", segment, () -> controlCharacters(executor));
            phase("encoding", "io", segment, () -> encoding(executor));
            phase("outputVolume", "io", segment, () -> outputVolume(executor));
            phase("exitCodes", "io", segment, () -> exitCodes(executor));
            phase("startFailures", "io", segment, () -> startFailures(executor));
            phase("timeoutBoundaries", "io", segment, () -> timeoutBoundaries(executor));
            phase("interruptHandling", "io", segment, () -> interruptHandling(executor));
            phase("concurrentAwaitAndClose", "io", segment, () -> concurrentAwaitAndClose(executor));
            phase("listenerBeforeStart", "io", segment, () -> listenerBeforeStart(executor));
            phase("environmentAndDirectory", "lifecycle", segment, () -> environmentAndDirectory(executor));
            phase("registryContract", "lifecycle", segment, () -> registryContract(executor));
            phase("threadCleanup", "lifecycle", segment, () -> threadCleanup(executor));
            phase("rapidLifecycle", "lifecycle", segment, () -> rapidLifecycle(executor));
            phase("executeRegressions", "lifecycle", segment, () -> executeRegressions(executor));
            phase("parallelSessions", "lifecycle", segment, () -> parallelSessions(executor));
            phase("outputBufferUnit", "lifecycle", segment, () -> outputBufferUnit());
            phase("registryStubUnit", "edge", segment, () -> registryStubUnit());
            phase("outputBoundaryUnit", "edge", segment, () -> outputBoundaryUnit());
            phase("optionsValidationUnit", "edge", segment, () -> optionsValidationUnit());
            phase("openParity", "edge", segment, () -> openParity(executor));
            phase("sessionIdentity", "edge", segment, () -> sessionIdentity(executor));
            phase("reentrantClose", "edge", segment, () -> reentrantClose(executor));
            phase("stdinFloodClose", "edge", segment, () -> stdinFloodClose(executor));
            phase("unicodeLongLine", "edge", segment, () -> unicodeLongLine(executor));
            phase("interruptClose", "edge", segment, () -> interruptClose(executor));
            phase("daemonThreads", "edge", segment, () -> daemonThreads(executor));
            phase("emptyLines", "edge", segment, () -> emptyLines(executor));
            phase("gbkEncoding", "edge", segment, () -> gbkEncoding(executor));
            phase("nullInputs", "edge", segment, () -> nullInputs(executor));
            phase("crossExecutorRegistry", "edge", segment, () -> crossExecutorRegistry(executor));
        } finally {
            CmdSessions.instance().closeAll();
            executor.close();
        }
        System.out.println("CHECKS=" + checks + " FAILURES=" + FAILURES.size());
        for (String failure : FAILURES) {
            System.out.println("FAIL " + failure);
        }
        if (!FAILURES.isEmpty()) {
            System.exit(1);
        }
    }

    /**
     * 能力位：支持会话与整树终止。
     *
     * @param executor 执行器
     */
    private static void capability(ProcessCmdExecutor executor) {
        check("supports session", executor.supportsSession());
        check("promises tree termination", executor.supportsTreeTermination());
    }

    /**
     * 正常退出：状态、退出码、结果与回放。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void normalExit(ProcessCmdExecutor executor) throws Exception {
        CmdSession session = executor.open(shell("echo session-hello"), CmdOptions.none());
        check("session id is not empty", session.id() != null && !session.id().isEmpty());
        check("session keeps command text", session.command().contains("session-hello"));
        check("pid is available while running", session.pid() > 0);
        check("state is not terminal before await", !session.state().isTerminal());
        check("exit code is null while running", session.exitCode() == null);
        check("end time is zero while running", session.endTimeMillis() == 0L);

        CmdResult result = session.await();
        check("normal exit code is 0", result.getExitCode() == 0);
        check("result contains stdout", result.getStdout().contains("session-hello"));
        check("state is CLOSED", session.state() == CmdSessionState.CLOSED);
        check("isAlive is false after exit", !session.isAlive());
        check("end time is recorded", session.endTimeMillis() > 0);
        check("exit code is readable", Integer.valueOf(0).equals(session.exitCode()));
        check("toResult is available after exit", session.toResult() != null);
        session.close();
        check("tree is clean after close", waitUntil(() -> !session.treeAlive(), 3000L));

        CmdSessions.instance().remove(session.id());
    }

    /**
     * 实时推送：序号递增、监听器异常不影响执行。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void streaming(ProcessCmdExecutor executor) throws Exception {
        CmdSession session = executor.open(delayedLines("first", "second"), CmdOptions.none());
        List<CmdOutputLine> received = new CopyOnWriteArrayList<>();
        session.onOutput(received::add);
        session.onOutput(line -> {
            throw new IllegalStateException("listener failure");
        });

        CmdResult result = session.await();
        check("listener receives pushed lines", received.size() >= 2);
        boolean ordered = true;
        long previous = 0L;
        for (CmdOutputLine line : received) {
            if (line.seq() <= previous) {
                ordered = false;
            }
            previous = line.seq();
        }
        check("push sequence increases", ordered);
        check("push text matches", received.stream().anyMatch(line -> line.text().contains("second")));
        check("listener failure does not break execution", result.getExitCode() == 0);
        check("replay keeps all lines", session.stdout().lines().size() >= 2);

        CmdSessions.instance().remove(session.id());
    }

    /**
     * 有界回放：保留头部与尾部，中间只计数。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void boundedReplay(ProcessCmdExecutor executor) throws Exception {
        CmdSession session = executor.open(numberedLines(10), CmdOptions.none().withOutputLimits(2, 2));
        CmdResult result = session.await();
        check("replay counts all lines", session.stdout().size() == 10);
        check("replay keeps head and tail only", session.stdout().lines().size() == 4);
        check("replay reports truncation", session.stdout().truncated());
        check("replay head is first two lines", session.stdout().head(2).equals(List.of("line1", "line2")));
        check("replay tail is last two lines", session.stdout().tail(2).equals(List.of("line9", "line10")));
        check("result text uses bounded replay", result.getStdout().contains("line1")
                && result.getStdout().contains("line10"));

        CmdSessions.instance().remove(session.id());
    }

    /**
     * 标准输入：写入完成后关闭输入管道，子进程能读到 EOF。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void stdin(ProcessCmdExecutor executor) throws Exception {
        CmdSession session = executor.open(shell(isWindows() ? "more" : "cat"),
                CmdOptions.none().withStdin("alpha\nbeta\n"));
        CmdResult result = session.await();
        check("stdin is written", result.getStdout().contains("alpha"));
        check("stdin keeps multiple lines", result.getStdout().contains("beta"));
        check("stdin EOF lets process exit", result.getExitCode() == 0);

        remove(session);

        CmdSession unicode = executor.open(helper("stdin"),
                CmdOptions.none().withCharset(StandardCharsets.UTF_8).withStdin("中文输入\n"));
        unicode.await();
        check("stdin uses the configured charset", unicode.stdout().lines().equals(List.of("中文输入")));
        remove(unicode);

        CmdSession closed = executor.open(shell(isWindows() ? "more" : "cat"), CmdOptions.timeout(5000L));
        CmdResult closedResult = closed.await();
        check("null stdin closes the pipe",
                closedResult.getExitCode() == 0 && closedResult.getStdout().isEmpty());
        remove(closed);

        CmdSession quickExit = executor.open(shell("exit 0"), CmdOptions.none().withStdin("payload".repeat(1000)));
        check("stdin write failure does not break exit", quickExit.await().getExitCode() == 0);
        remove(quickExit);
    }

    /**
     * 关闭：同步生效、幂等。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void closeIdempotent(ProcessCmdExecutor executor) throws Exception {
        CmdSession session = executor.open(sleep(30), CmdOptions.none());
        check("long command is alive", session.isAlive());
        check("long command has pid", session.pid() > 0);

        long begin = System.currentTimeMillis();
        session.close();
        long elapsed = System.currentTimeMillis() - begin;
        check("process is dead when close returns", !session.isAlive());
        check("close leads to CLOSED", session.state() == CmdSessionState.CLOSED);
        check("close returns in bounded time", elapsed < 5000L);

        session.close();
        session.close(false);
        check("repeated close keeps terminal state", session.state().isTerminal());
        check("repeated close keeps process dead", !session.isAlive());
        check("completion is done after close", session.completion().isDone());
        check("exit code is available after close", session.exitCode() != null);

        CmdSessions.instance().remove(session.id());
    }

    /**
     * 整树终止：直接子进程已退出时，close 仍需清理运行期跟踪到的孙进程。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void treeTermination(ProcessCmdExecutor executor) throws Exception {
        CmdSession session = executor.open(orphanTree(60L, 2L), CmdOptions.none());
        CmdResult result = session.await();
        check("direct child exits while grandchild lives", result.getExitCode() == 0 && !session.isAlive());
        check("tracked grandchild keeps tree alive", waitUntil(session::treeAlive, 3000L));
        session.close();
        check("close cleans grandchild after direct child exit",
                waitUntil(() -> !session.treeAlive(), 5000L));

        CmdSessions.instance().remove(session.id());
    }

    /**
     * completion 只等直接子进程；超时到点主动关闭。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void completionAndTimeout(ProcessCmdExecutor executor) throws Exception {
        CmdSession longRunning = executor.open(sleep(30), CmdOptions.none());
        check("completion is pending while running", !longRunning.completion().isDone());
        check("toResult is null while running", longRunning.toResult() == null);
        check("awaitTermination returns false while running",
                !longRunning.awaitTermination(100L, TimeUnit.MILLISECONDS));
        longRunning.close(false);
        check("completion completes after close",
                longRunning.completion().get(5L, TimeUnit.SECONDS) != null);
        CmdSessions.instance().remove(longRunning.id());

        CmdSession timed = executor.open(sleep(30), CmdOptions.timeout(700L));
        check("timeout session reaches terminal state",
                timed.awaitTermination(10L, TimeUnit.SECONDS));
        check("timeout state is TIMED_OUT", timed.state() == CmdSessionState.TIMED_OUT);
        check("timeout kills the process", !timed.isAlive());
        CmdResult timedResult = timed.toResult();
        check("timeout result is marked", timedResult != null && timedResult.isTimeout());
        check("timeout exit code is -1",
                timedResult != null && timedResult.getExitCode() == CmdResult.EXIT_CODE_TIMEOUT);
        check("timeout session is no longer active", !timed.state().isActive());

        CmdSessions.instance().remove(timed.id());
    }

    /**
     * 按标识关闭：注册表移除即关闭。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void closeById(ProcessCmdExecutor executor) throws Exception {
        CmdSession session = executor.open(sleep(30), CmdOptions.none());
        String id = session.id();
        check("registry resolves session by id", CmdSessions.instance().get(id) == session);
        check("registry counts active session", CmdSessions.instance().activeCount() > 0);
        check("registry removes and closes by id", CmdSessions.instance().remove(id));
        check("removed session is dead", !session.isAlive());
        check("registry no longer returns removed session", CmdSessions.instance().get(id) == null);
        check("second removal reports absent", !CmdSessions.instance().remove(id));
    }

    /**
     * 注册表淘汰：终态按空闲 TTL 淘汰，超上限先淘汰活动会话。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void registryEviction(ProcessCmdExecutor executor) throws Exception {
        CmdSessions registry = new CmdSessions(1000L, 2);
        CmdSession expired = executor.open(shell("echo ttl"), CmdOptions.none());
        expired.await();
        registry.register(expired);
        check("terminal session visible before ttl", registry.get(expired.id()) != null);
        Thread.sleep(1500L);
        check("terminal session evicted after ttl", registry.get(expired.id()) == null);

        CmdSession first = executor.open(sleep(30), CmdOptions.none());
        CmdSession second = executor.open(sleep(30), CmdOptions.none());
        registry.register(first);
        registry.register(second);
        CmdSession third = executor.open(sleep(30), CmdOptions.none());
        registry.register(third);
        check("oldest active session is closed on overflow", !first.isAlive());
        check("evicted active session leaves registry", registry.get(first.id()) == null);
        check("registry size stays within limit", registry.size() <= 2);

        second.close();
        third.close();
        CmdSessions.instance().remove(expired.id());
        CmdSessions.instance().remove(first.id());
        CmdSessions.instance().remove(second.id());
        CmdSessions.instance().remove(third.id());
    }

    /**
     * execute 与会话路径等价，并保留超时与空命令语义。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void executeSugar(ProcessCmdExecutor executor) throws Exception {
        CmdResult viaExecute = executor.execute("echo sugar-check");
        CmdSession session = executor.open("echo sugar-check", CmdOptions.none());
        CmdResult viaSession = session.await();
        check("execute and session share exit code", viaExecute.getExitCode() == viaSession.getExitCode());
        check("execute and session share output",
                viaExecute.getStdout().trim().equals(viaSession.getStdout().trim()));
        CmdSessions.instance().remove(session.id());

        CmdResult timedOut = executor.execute(sleepScript(30), 800L, TimeUnit.MILLISECONDS);
        check("execute marks timeout", timedOut.isTimeout());
        check("execute timeout exit code is -1", timedOut.getExitCode() == CmdResult.EXIT_CODE_TIMEOUT);

        CmdResult empty = executor.execute("");
        check("empty command reports error code", empty.getExitCode() == CmdResult.EXIT_CODE_ERROR);
        CmdSession failed = executor.open("", CmdOptions.none());
        check("empty command session is terminal", failed.state().isTerminal() && !failed.isAlive());
        check("empty command session keeps failure",
                failed.toResult() != null && failed.toResult().getThrowable() != null);
        CmdSessions.instance().remove(failed.id());
    }

    /**
     * 输出通道分离：stdout 与 stderr 各自回放，推送行带正确通道标记。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void streamSeparation(ProcessCmdExecutor executor) throws Exception {
        CmdSession session = executor.open(nativeMixed(), CmdOptions.none());
        List<CmdOutputLine> received = new CopyOnWriteArrayList<>();
        session.onOutput(received::add);
        CmdResult result = session.await();
        check("mixed output exits 0", result.getExitCode() == 0);
        check("stdout replay keeps only stdout",
                trimmedLines(session.stdout()).equals(List.of("out-1", "out-2")));
        check("stderr replay keeps only stderr",
                trimmedLines(session.stderr()).equals(List.of("err-1", "err-2")));
        check("pushed lines carry the channel flag",
                received.stream().filter(CmdOutputLine::stderr).allMatch(line -> line.text().startsWith("err-"))
                        && received.stream().filter(line -> !line.stderr())
                        .allMatch(line -> line.text().startsWith("out-")));
        check("result stdout excludes stderr",
                result.getStdout().contains("out-1") && !result.getStdout().contains("err-1"));
        check("result stderr excludes stdout",
                result.getStderr().contains("err-1") && !result.getStderr().contains("out-1"));
        check("both channels reach the listener", received.size() == 4);
        check("push sequence is unique",
                received.stream().map(CmdOutputLine::seq).distinct().count() == received.size());
        remove(session);
    }

    /**
     * 回车、退格与无换行结尾：逐字符语义与终端一致。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void controlCharacters(ProcessCmdExecutor executor) throws Exception {
        CmdSession session = executor.open(helper("control"), CmdOptions.none());
        session.await();
        check("control output has three lines", session.stdout().lines().size() == 3);
        check("carriage return overwrites the line", session.stdout().lines().get(0).equals("prog 100%"));
        check("backspace erases the previous char", session.stdout().lines().get(1).equals("abX"));
        check("unterminated last line is flushed at eof",
                session.stdout().lines().get(2).equals("no-newline-at-eof"));
        check("control output counts three lines", session.stdout().size() == 3);
        remove(session);
    }

    /**
     * 输出编码：显式 UTF-8 时中文按原样解码。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void encoding(ProcessCmdExecutor executor) throws Exception {
        CmdSession session = executor.open(helper("unicode"), CmdOptions.none().withCharset(StandardCharsets.UTF_8));
        session.await();
        check("utf-8 output is decoded", session.stdout().lines().equals(List.of("中文输出")));
        remove(session);
    }

    /**
     * 输出规模：大量行触发有界回放，超长单行不被拆分。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void outputVolume(ProcessCmdExecutor executor) throws Exception {
        CmdSession flood = executor.open(helper("flood", "20000"), CmdOptions.none().withOutputLimits(10, 10));
        CmdResult floodResult = flood.await();
        check("flood counts every line", flood.stdout().size() == 20000);
        check("flood keeps bounded lines", flood.stdout().lines().size() == 20);
        check("flood marks truncation", flood.stdout().truncated());
        check("flood keeps first and last line", flood.stdout().head(1).equals(List.of("line0"))
                && flood.stdout().tail(1).equals(List.of("line19999")));
        check("flood result stays bounded", floodResult.getStdout().length() < 512);
        remove(flood);

        CmdSession longLine = executor.open(helper("longline", "200000"), CmdOptions.none());
        longLine.await();
        check("long single line is not split", longLine.stdout().size() == 1);
        check("long single line keeps its length", longLine.stdout().lines().get(0).length() == 200000);
        remove(longLine);

        CmdSession zeroReplay = executor.open(nativeMixed(), CmdOptions.none().withOutputLimits(0, 0));
        List<CmdOutputLine> pushed = new CopyOnWriteArrayList<>();
        zeroReplay.onOutput(pushed::add);
        zeroReplay.await();
        check("zero replay still pushes lines", pushed.size() == 4);
        check("zero replay keeps no lines", zeroReplay.stdout().lines().isEmpty()
                && zeroReplay.stderr().lines().isEmpty());
        check("zero replay still counts lines", zeroReplay.stdout().size() == 2
                && zeroReplay.stderr().size() == 2 && zeroReplay.stdout().truncated());
        remove(zeroReplay);
    }

    /**
     * 退出码：非 0 退出码在会话与 execute 两条入口都保留。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void exitCodes(ProcessCmdExecutor executor) throws Exception {
        CmdSession session = executor.open(shell("exit 7"), CmdOptions.none());
        CmdResult result = session.await();
        check("non-zero exit code is preserved", result.getExitCode() == 7);
        check("non-zero exit is not success", !result.isSuccess());
        check("session exit code matches result", Integer.valueOf(7).equals(session.exitCode()));
        remove(session);

        CmdResult viaExecute = executor.execute(shell("exit 7"));
        check("execute preserves non-zero exit code", viaExecute.getExitCode() == 7 && !viaExecute.isSuccess());
    }

    /**
     * 启动失败：命令不存在或工作目录不存在时，返回终态失败会话而不是抛异常。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void startFailures(ProcessCmdExecutor executor) throws Exception {
        CmdSession missing = executor.open(new String[]{"chua-command-that-does-not-exist-xyz"}, CmdOptions.none());
        check("missing program is a terminal session",
                missing.state() == CmdSessionState.CLOSED && !missing.isAlive());
        check("missing program reports error code",
                Integer.valueOf(CmdResult.EXIT_CODE_ERROR).equals(missing.exitCode()));
        check("missing program keeps the cause",
                missing.toResult() != null && missing.toResult().getThrowable() != null);
        check("missing program completes its future", missing.completion().isDone());
        check("missing program await returns immediately",
                missing.await().getExitCode() == CmdResult.EXIT_CODE_ERROR);
        check("missing program has no pid", missing.pid() == -1L);
        missing.close();
        check("closing a failed session is a no-op", missing.state() == CmdSessionState.CLOSED);
        remove(missing);

        CmdSession emptyArray = executor.open(new String[0], CmdOptions.none());
        check("empty array is a terminal failure", emptyArray.state() == CmdSessionState.CLOSED
                && Integer.valueOf(CmdResult.EXIT_CODE_ERROR).equals(emptyArray.exitCode())
                && emptyArray.toResult() != null
                && emptyArray.toResult().getThrowable() instanceof IllegalArgumentException);
        remove(emptyArray);

        File missingDirectory = new File(System.getProperty("java.io.tmpdir"),
                "cmd-session-missing-" + System.nanoTime());
        CmdSession badDirectory = executor.open(shell("exit 0"),
                CmdOptions.none().withWorkingDirectory(missingDirectory));
        check("missing working directory fails to start", badDirectory.state() == CmdSessionState.CLOSED
                && Integer.valueOf(CmdResult.EXIT_CODE_ERROR).equals(badDirectory.exitCode()));
        remove(badDirectory);

        CmdSession nullOptions = executor.open(shell("exit 0"), null);
        check("null options fall back to defaults", nullOptions.await().getExitCode() == 0);
        remove(nullOptions);
    }

    /**
     * 超时边界：自然退出取消看门狗、极小超时仍收敛、零等待的布尔语义。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void timeoutBoundaries(ProcessCmdExecutor executor) throws Exception {
        CmdSession natural = executor.open(sleep(1), CmdOptions.timeout(5000L));
        CmdResult naturalResult = natural.await();
        check("natural exit cancels the watchdog", natural.state() == CmdSessionState.CLOSED);
        check("natural exit is not marked timeout", !naturalResult.isTimeout());
        remove(natural);

        CmdSession tiny = executor.open(sleep(30), CmdOptions.timeout(1L));
        check("tiny timeout still reaches terminal", tiny.awaitTermination(10L, TimeUnit.SECONDS));
        check("tiny timeout marks TIMED_OUT", tiny.state() == CmdSessionState.TIMED_OUT && !tiny.isAlive());
        remove(tiny);

        CmdSession running = executor.open(sleep(30), CmdOptions.none());
        check("zero wait is false while running", !running.awaitTermination(0L, TimeUnit.MILLISECONDS));
        running.close(false);
        check("zero wait is true when terminal", running.awaitTermination(0L, TimeUnit.MILLISECONDS));
        remove(running);

        long floodBegin = System.currentTimeMillis();
        CmdSession flooding = executor.open(helper("flood", "200000"), CmdOptions.timeout(200L));
        check("flooding session times out", flooding.awaitTermination(15L, TimeUnit.SECONDS));
        check("flooding timeout marks TIMED_OUT", flooding.state() == CmdSessionState.TIMED_OUT);
        check("flooding timeout kills the process", !flooding.isAlive());
        check("flooding timeout returns promptly", System.currentTimeMillis() - floodBegin < 10000L);
        flooding.close(false);
        remove(flooding);

        check("timeout unit converts to millis",
                CmdOptions.timeout(1L, TimeUnit.SECONDS).timeoutMillis() == 1000L);
        boolean nullUnitRejected = false;
        try {
            CmdOptions.timeout(1L, null);
        } catch (IllegalArgumentException e) {
            nullUnitRejected = true;
        }
        check("null timeout unit is rejected", nullUnitRejected);
    }

    /**
     * 中断：await 抛出 InterruptedException，execute 返回错误结果并保留中断标记。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void interruptHandling(ProcessCmdExecutor executor) throws Exception {
        CmdSession blocking = executor.open(sleep(30), CmdOptions.none());
        AtomicReference<Throwable> awaitFailure = new AtomicReference<>();
        Thread awaiter = new Thread(() -> {
            try {
                blocking.await();
            } catch (Throwable t) {
                awaitFailure.set(t);
            }
        }, "probe-await");
        awaiter.setDaemon(true);
        awaiter.start();
        Thread.sleep(300L);
        awaiter.interrupt();
        awaiter.join(5000L);
        check("await interrupt throws InterruptedException", awaitFailure.get() instanceof InterruptedException);
        blocking.close(false);
        remove(blocking);

        AtomicReference<CmdResult> interruptedResult = new AtomicReference<>();
        AtomicBoolean interruptFlag = new AtomicBoolean();
        Thread executorThread = new Thread(() -> {
            interruptedResult.set(executor.execute(sleep(30)));
            interruptFlag.set(Thread.currentThread().isInterrupted());
        }, "probe-execute");
        executorThread.setDaemon(true);
        executorThread.start();
        Thread.sleep(400L);
        executorThread.interrupt();
        executorThread.join(10000L);
        check("interrupted execute returns an error result",
                interruptedResult.get() != null
                        && interruptedResult.get().getExitCode() == CmdResult.EXIT_CODE_ERROR);
        check("interrupted execute preserves the interrupt flag", interruptFlag.get());
    }

    /**
     * 并发等待与关闭：多个等待者都拿到同一个终态结果。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void concurrentAwaitAndClose(ProcessCmdExecutor executor) throws Exception {
        CmdSession session = executor.open(sleep(30), CmdOptions.none());
        List<CmdResult> results = new CopyOnWriteArrayList<>();
        List<Throwable> failures = new CopyOnWriteArrayList<>();
        Thread[] waiters = new Thread[4];
        for (int i = 0; i < waiters.length; i++) {
            waiters[i] = new Thread(() -> {
                try {
                    results.add(session.await());
                } catch (Throwable t) {
                    failures.add(t);
                }
            }, "probe-concurrent-" + i);
            waiters[i].setDaemon(true);
            waiters[i].start();
        }
        Thread.sleep(200L);
        session.close(false);
        for (Thread waiter : waiters) {
            waiter.join(5000L);
        }
        check("concurrent await has no failures", failures.isEmpty());
        check("concurrent await all return results", results.size() == 4);
        check("concurrent await sees one exit code",
                results.stream().map(CmdResult::getExitCode).distinct().count() == 1);
        remove(session);

        CmdSession closing = executor.open(sleep(30), CmdOptions.none());
        List<Throwable> closeFailures = new CopyOnWriteArrayList<>();
        Thread[] closers = new Thread[4];
        for (int i = 0; i < closers.length; i++) {
            closers[i] = new Thread(() -> {
                try {
                    closing.close(false);
                } catch (Throwable t) {
                    closeFailures.add(t);
                }
            }, "probe-close-" + i);
            closers[i].setDaemon(true);
            closers[i].start();
        }
        for (Thread closer : closers) {
            closer.join(5000L);
        }
        check("concurrent close has no failures", closeFailures.isEmpty());
        check("concurrent close leaves process dead", !closing.isAlive() && closing.state().isTerminal());
        remove(closing);
    }

    /**
     * 启动前监听器：能看到进程的第一行输出。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void listenerBeforeStart(ProcessCmdExecutor executor) throws Exception {
        List<CmdOutputLine> early = new CopyOnWriteArrayList<>();
        CmdSession session = executor.open(nativeMixed(), CmdOptions.none(), early::add);
        CmdResult result = session.await();
        check("listener at open sees every line", result.getExitCode() == 0 && early.size() == 4);
        check("listener at open sees both channels",
                early.stream().anyMatch(CmdOutputLine::stderr)
                        && early.stream().anyMatch(line -> !line.stderr()));
        check("listener at open keeps stdout order",
                early.stream().filter(line -> !line.stderr()).map(line -> line.text().trim()).toList()
                        .equals(List.of("out-1", "out-2")));
        AtomicInteger lateLines = new AtomicInteger();
        session.onOutput(line -> lateLines.incrementAndGet());
        Thread.sleep(100L);
        check("late listener receives nothing", lateLines.get() == 0);
        boolean rejected = false;
        try {
            session.onOutput(null);
        } catch (NullPointerException e) {
            rejected = true;
        }
        check("null listener is rejected", rejected);
        remove(session);

        CmdSession plain = executor.open(shell("exit 0"), CmdOptions.none(), null);
        check("null listener at open is allowed", plain.await().getExitCode() == 0);
        remove(plain);
    }

    /**
     * 环境变量与工作目录：继承/隔离两种口径和目录透传。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void environmentAndDirectory(ProcessCmdExecutor executor) throws Exception {
        Map<String, String> environment = new HashMap<>();
        environment.put("CMD_PROBE", "v1");
        CmdSession inherited = executor.open(shell(environmentScript()),
                CmdOptions.none().withEnvironment(environment));
        inherited.await();
        check("custom environment variable is visible", inherited.stdout().text().contains("[v1]"));
        check("parent environment is inherited by default", inherited.stdout().text().contains("PATH-SET"));
        remove(inherited);

        CmdSession isolated = executor.open(shell(environmentScript()),
                CmdOptions.none().withEnvironment(environment).withEnvironmentInheritance(false));
        isolated.await();
        check("isolated environment keeps custom variable", isolated.stdout().text().contains("[v1]"));
        check("isolated environment drops parent variables", isolated.stdout().text().contains("PATH-UNSET"));
        remove(isolated);

        CmdSession overridden = executor.open(shell(isWindows() ? "echo %PATH%" : "echo \"$PATH\""),
                CmdOptions.none().withEnvironment(Map.of("PATH", "cmd-probe-path")));
        overridden.await();
        check("environment override wins", overridden.stdout().text().contains("cmd-probe-path"));
        remove(overridden);

        Path temporary = Files.createTempDirectory("cmd-session-cwd");
        try {
            CmdSession cwd = executor.open(shell(printDirectoryCommand()),
                    CmdOptions.none().withWorkingDirectory(temporary.toFile()));
            cwd.await();
            File printed = new File(cwd.stdout().text().trim());
            check("working directory is honored",
                    printed.getCanonicalFile().equals(temporary.toFile().getCanonicalFile()));
            remove(cwd);
        } finally {
            Files.deleteIfExists(temporary);
        }

        Path unicodeDirectory = Files.createTempDirectory("cmd-会话-");
        try {
            CmdSession unicodeCwd = executor.open(shell("echo marker> marker.txt"),
                    CmdOptions.none().withWorkingDirectory(unicodeDirectory.toFile()));
            check("unicode working directory exits", unicodeCwd.await().getExitCode() == 0);
            Path marker = unicodeDirectory.resolve("marker.txt");
            check("unicode working directory is honored", Files.exists(marker)
                    && Files.readString(marker, StandardCharsets.UTF_8).contains("marker"));
            remove(unicodeCwd);
        } finally {
            Files.deleteIfExists(unicodeDirectory.resolve("marker.txt"));
            Files.deleteIfExists(unicodeDirectory);
        }

        Map<String, String> mutable = new HashMap<>();
        mutable.put("A", "1");
        CmdOptions copied = CmdOptions.none().withEnvironment(mutable);
        mutable.put("B", "2");
        check("options copy the environment map", copied.environment().size() == 1);

        boolean negativeRejected = false;
        try {
            new CmdOptions(-1L, null, Map.of(), null, StandardCharsets.UTF_8, 1, 1, true);
        } catch (IllegalArgumentException e) {
            negativeRejected = true;
        }
        check("negative timeout is rejected", negativeRejected);
    }

    /**
     * 注册表契约：空标识、排序、closeAll、零 TTL 与自定义注册表。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void registryContract(ProcessCmdExecutor executor) throws Exception {
        check("registry ignores null id", CmdSessions.instance().get(null) == null);
        check("registry ignores empty id", CmdSessions.instance().get("") == null);
        check("registry removal ignores null id", !CmdSessions.instance().remove(null));
        check("registry removal ignores empty id", !CmdSessions.instance().remove(""));

        CmdSession first = executor.open(sleep(30), CmdOptions.none());
        Thread.sleep(5L);
        CmdSession second = executor.open(sleep(30), CmdOptions.none());
        Thread.sleep(5L);
        CmdSession third = executor.open(sleep(30), CmdOptions.none());
        List<CmdSession> listed = CmdSessions.instance().list();
        boolean sorted = true;
        long previous = Long.MIN_VALUE;
        for (CmdSession item : listed) {
            if (item.startTimeMillis() < previous) {
                sorted = false;
            }
            previous = item.startTimeMillis();
        }
        check("registry list is sorted by start time", sorted);
        check("registry list contains opened sessions",
                listed.contains(first) && listed.contains(second) && listed.contains(third));
        boolean immutable = false;
        try {
            listed.add(null);
        } catch (UnsupportedOperationException e) {
            immutable = true;
        }
        check("registry list is immutable", immutable);
        CmdSessions.instance().closeAll();
        check("closeAll terminates active sessions",
                !first.isAlive() && !second.isAlive() && !third.isAlive());
        check("closeAll empties the registry", CmdSessions.instance().list().isEmpty());

        CmdSessions zeroTtl = new CmdSessions(0L, 8);
        CmdSession expired = executor.open(shell("exit 0"), CmdOptions.none());
        expired.await();
        zeroTtl.register(expired);
        check("zero ttl evicts on next access", zeroTtl.get(expired.id()) == null);
        remove(expired);

        CmdSessions zeroTtlActive = new CmdSessions(0L, 8);
        CmdSession active = executor.open(sleep(30), CmdOptions.none());
        zeroTtlActive.register(active);
        check("zero ttl keeps active sessions", zeroTtlActive.get(active.id()) == active);
        active.close(false);
        remove(active);

        CmdSessions custom = new CmdSessions(60000L, 8);
        CmdSession left = executor.open(sleep(30), CmdOptions.none());
        CmdSession right = executor.open(sleep(30), CmdOptions.none());
        custom.register(left);
        custom.register(right);
        check("custom registry counts active sessions", custom.activeCount() == 2);
        custom.closeAll();
        check("custom closeAll terminates sessions", !left.isAlive() && !right.isAlive());
        check("custom closeAll empties the registry", custom.size() == 0);
        remove(left);
        remove(right);

        boolean nullRejected = false;
        try {
            CmdSessions.instance().register(null);
        } catch (NullPointerException e) {
            nullRejected = true;
        }
        check("registry rejects null session", nullRejected);

        CmdSessions ttlTree = new CmdSessions(0L, 8);
        CmdSession orphan = executor.open(orphanTree(60L, 1L), CmdOptions.none());
        orphan.await();
        check("ttl eviction target keeps a tracked grandchild", waitUntil(orphan::treeAlive, 3000L));
        ttlTree.register(orphan);
        ttlTree.get(orphan.id());
        check("ttl eviction cleans descendants", waitUntil(() -> !orphan.treeAlive(), 5000L));
        remove(orphan);
    }

    /**
     * 线程回收：关闭会话后读取线程、等待线程与树观察线程都应退出。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void threadCleanup(ProcessCmdExecutor executor) throws Exception {
        Thread.sleep(300L);
        long baseline = countSessionThreads();
        List<CmdSession> batch = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            batch.add(executor.open(sleep(3), CmdOptions.none()));
        }
        check("session threads exist while running", countSessionThreads() > baseline);
        CmdSessions.instance().closeAll();
        check("session threads exit after close", waitUntil(() -> countSessionThreads() <= baseline, 5000L));
        check("closed batch leaves the registry", CmdSessions.instance().list().isEmpty());
    }

    /**
     * 快速启停与自然退出竞争：所有路径都收敛到终态，不挂起。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void rapidLifecycle(ProcessCmdExecutor executor) throws Exception {
        boolean rapidOk = true;
        long begin = System.currentTimeMillis();
        for (int i = 0; i < 10; i++) {
            CmdSession session = executor.open(sleep(30), CmdOptions.none());
            session.close(false);
            if (session.isAlive() || !session.state().isTerminal()) {
                rapidOk = false;
            }
            remove(session);
        }
        check("rapid open/close leaves no live session", rapidOk);
        check("rapid open/close stays fast", System.currentTimeMillis() - begin < 20000L);

        boolean raceOk = true;
        for (int i = 0; i < 5; i++) {
            CmdSession session = executor.open(shell("exit 0"), CmdOptions.none());
            session.close(false);
            if (session.isAlive() || !session.state().isTerminal()) {
                raceOk = false;
            }
            remove(session);
        }
        check("close racing with natural exit converges", raceOk);
    }

    /**
     * 既有入口回归：executeWithOutput、executeAsync、数组/字符串执行与扩展 stdin。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void executeRegressions(ProcessCmdExecutor executor) throws Exception {
        List<String> callbackLines = new CopyOnWriteArrayList<>();
        CmdResult withOutput = executor.executeWithOutput(nativeMixed(), 0L, null, new LineCallback() {
            /**
             * OnLine
             */
            @Override
            public void onLine(String line) {
                callbackLines.add(line);
            }
        }, new File("."), null, null);
        check("executeWithOutput still runs", withOutput.getExitCode() == 0);
        check("executeWithOutput still streams lines", callbackLines.size() >= 2);

        CmdResult mixed = executor.execute(nativeMixed());
        check("execute keeps stderr separate", mixed.getStdout().contains("out-1")
                && !mixed.getStdout().contains("err-1")
                && mixed.getStderr().contains("err-1")
                && !mixed.getStderr().contains("out-1"));

        AtomicReference<Throwable> lineFailure = new AtomicReference<>();
        CmdResult invalid = executor.executeWithOutput("", 0L, null, new LineCallback() {
            /**
             * OnError
             */
            @Override
            public void onError(String command, Throwable throwable) {
                lineFailure.set(throwable);
            }
        });
        check("executeWithOutput reports invalid command",
                invalid.getExitCode() == CmdResult.EXIT_CODE_ERROR && lineFailure.get() != null);

        AtomicReference<CmdResult> asyncResult = new AtomicReference<>();
        CountDownLatch asyncDone = new CountDownLatch(1);
        executor.executeAsync(shell("exit 3"), new CmdCallback() {
            /**
             * OnComplete
             */
            @Override
            public void onComplete(CmdResult result) {
                asyncResult.set(result);
                asyncDone.countDown();
            }

            /**
             * OnError
             */
            @Override
            public void onError(String command, Throwable throwable) {
                asyncDone.countDown();
            }
        });
        check("executeAsync completes", asyncDone.await(10L, TimeUnit.SECONDS));
        check("executeAsync keeps exit code", asyncResult.get() != null && asyncResult.get().getExitCode() == 3);

        AtomicReference<CmdResult> timeoutResult = new AtomicReference<>();
        AtomicLong timeoutSignals = new AtomicLong();
        CountDownLatch timeoutDone = new CountDownLatch(1);
        executor.executeAsync(sleep(30), 300L, TimeUnit.MILLISECONDS, new CmdCallback() {
            /**
             * OnComplete
             */
            @Override
            public void onComplete(CmdResult result) {
                timeoutResult.set(result);
                timeoutDone.countDown();
            }

            /**
             * OnTimeout
             */
            @Override
            public void onTimeout(String command, long timeout, TimeUnit unit) {
                timeoutSignals.incrementAndGet();
            }
        });
        check("executeAsync timeout completes", timeoutDone.await(10L, TimeUnit.SECONDS));
        check("executeAsync reports timeout callback", timeoutSignals.get() == 1L);
        check("executeAsync timeout result", timeoutResult.get() != null && timeoutResult.get().isTimeout()
                && timeoutResult.get().getExitCode() == CmdResult.EXIT_CODE_TIMEOUT);

        boolean nullCallbackAccepted = true;
        try {
            executor.executeAsync(shell("exit 0"), null);
        } catch (RuntimeException e) {
            nullCallbackAccepted = false;
        }
        check("executeAsync accepts null callback", nullCallbackAccepted);

        CmdResult array = executor.execute(shell("echo array-arg"));
        check("array execute passes arguments", array.getStdout().contains("array-arg"));
        CmdResult string = executor.execute("echo string-arg");
        check("string execute parses the command", string.getStdout().contains("string-arg"));

        CmdResult withInput = executor.execute(shell(isWindows() ? "more" : "cat"),
                0L, null, null, null, "alpha\nbeta\n");
        check("execute extension writes stdin",
                withInput.getStdout().contains("alpha") && withInput.getStdout().contains("beta"));
    }

    /**
     * 并发会话：多进程同时运行，输出不串流、标识不重复。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void parallelSessions(ProcessCmdExecutor executor) throws Exception {
        List<CmdSession> sessions = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        Set<Long> pids = new HashSet<>();
        for (int i = 0; i < 5; i++) {
            CmdSession session = executor.open(nativeMixed(), CmdOptions.none());
            sessions.add(session);
            ids.add(session.id());
            pids.add(session.pid());
        }
        check("parallel sessions get unique ids", ids.size() == sessions.size());
        check("parallel sessions get unique pids", pids.size() == sessions.size());
        boolean isolated = true;
        for (CmdSession session : sessions) {
            CmdResult result = session.await();
            if (result.getExitCode() != 0 || !trimmedLines(session.stdout()).equals(List.of("out-1", "out-2"))
                    || !trimmedLines(session.stderr()).equals(List.of("err-1", "err-2"))) {
                System.out.println("PARALLEL_MISMATCH exit=" + result.getExitCode()
                        + " out=" + session.stdout().lines() + " err=" + session.stderr().lines());
                isolated = false;
            }
            remove(session);
        }
        check("parallel sessions keep their own output", isolated);
    }

    /**
     * 回放缓冲的纯内存语义：空缓冲、头尾保留、零尾与并发追加。
     *
     * @throws InterruptedException 等待写入线程被中断
     */
    private static void outputBufferUnit() throws InterruptedException {
        CmdOutput empty = new CmdOutput(2, 2);
        check("empty buffer has no lines", empty.size() == 0 && empty.lines().isEmpty() && !empty.truncated());
        check("empty buffer text is empty", empty.text().isEmpty());
        check("empty buffer head and tail are empty", empty.head(5).isEmpty() && empty.tail(5).isEmpty());

        CmdOutput bounded = new CmdOutput(2, 2);
        for (int i = 0; i < 6; i++) {
            bounded.append("l" + i);
        }
        check("bounded buffer counts every line", bounded.size() == 6);
        check("bounded buffer reports truncation", bounded.truncated());
        check("bounded buffer keeps head and tail", bounded.lines().equals(List.of("l0", "l1", "l4", "l5")));
        check("bounded buffer caps head", bounded.head(10).equals(List.of("l0", "l1")));
        check("bounded buffer caps tail", bounded.tail(10).equals(List.of("l4", "l5")));
        check("bounded buffer tail zero is empty", bounded.tail(0).isEmpty());

        CmdOutput noTail = new CmdOutput(2, 0);
        for (int i = 0; i < 3; i++) {
            noTail.append("l" + i);
        }
        check("zero tail keeps head only", noTail.lines().equals(List.of("l0", "l1")) && noTail.truncated());

        boolean nullRejected = false;
        try {
            bounded.append(null);
        } catch (NullPointerException e) {
            nullRejected = true;
        }
        check("null output line is rejected", nullRejected);

        CmdOutput concurrent = new CmdOutput(10, 10);
        Thread[] writers = new Thread[4];
        for (int i = 0; i < writers.length; i++) {
            final int id = i;
            writers[i] = new Thread(() -> {
                for (int n = 0; n < 500; n++) {
                    concurrent.append("w" + id + "-" + n);
                }
            }, "probe-buffer-" + i);
            writers[i].setDaemon(true);
            writers[i].start();
        }
        for (Thread writer : writers) {
            writer.join(5000L);
        }
        check("concurrent append counts every line", concurrent.size() == 2000);
        check("concurrent append keeps bounded lines", concurrent.lines().size() == 20);
        check("concurrent append marks truncation", concurrent.truncated());
    }

    /**
     * 可抛出异常的验收阶段。
     */
    @FunctionalInterface
    private interface CheckPhase {

        /**
         * 执行阶段。
         *
         * @throws Exception 验收失败
         */
        void run() throws Exception;
    }

    /**
     * 执行一个验收阶段并输出耗时；分段运行时跳过其它分组的阶段。
     *
     * @param name    阶段名称
     * @param group   所属分组（core / io / lifecycle）
     * @param segment 本次运行的分组，{@code all} 表示全部
     * @param phase   阶段动作
     * @throws Exception 验收失败
     */
    private static void phase(String name, String group, String segment, CheckPhase phase) throws Exception {
        if (!"all".equals(segment) && !group.equals(segment)) {
            return;
        }
        long begin = System.currentTimeMillis();
        phase.run();
        System.out.println("PHASE " + name + " " + (System.currentTimeMillis() - begin) + "ms");
    }

    /**
     * 注册表纯内存契约：终态优先淘汰、活动会话淘汰、零 TTL、并发注册。
     */
    private static void registryStubUnit() throws Exception {
        long now = System.currentTimeMillis();
        CmdSessions registry = new CmdSessions(60000L, 2);
        StubSession first = new StubSession("stub-1", now, true);
        StubSession second = new StubSession("stub-2", now + 1L, true);
        registry.register(first);
        registry.register(second);
        check("stub registry keeps two sessions", registry.size() == 2);

        StubSession third = new StubSession("stub-3", now + 2L, true);
        registry.register(third);
        check("terminal overflow evicts the earliest ended",
                first.closeCalls() > 0 && registry.get(first.id()) == null);
        check("terminal overflow keeps newer sessions",
                registry.get(second.id()) == second && registry.get(third.id()) == third);

        CmdSessions activeRegistry = new CmdSessions(60000L, 1);
        StubSession older = new StubSession("active-1", now, false);
        StubSession newer = new StubSession("active-2", now + 1L, false);
        activeRegistry.register(older);
        activeRegistry.register(newer);
        check("active overflow closes the older session", older.closeCalls() > 0);
        check("active overflow keeps the newer session", activeRegistry.get(newer.id()) == newer);

        CmdSessions zeroTtl = new CmdSessions(0L, 4);
        StubSession terminalStub = new StubSession("ttl-1", now, true);
        zeroTtl.register(terminalStub);
        check("zero ttl evicts and closes terminal stub",
                zeroTtl.get(terminalStub.id()) == null && terminalStub.closeCalls() > 0);

        StubSession activeStub = new StubSession("ttl-2", now, false);
        zeroTtl.register(activeStub);
        check("zero ttl keeps active stub", zeroTtl.get(activeStub.id()) == activeStub);
        zeroTtl.closeAll();
        check("closeAll closes active stub", activeStub.closeCalls() > 0);

        CmdSessions concurrent = new CmdSessions(60000L, 8);
        List<StubSession> stubs = new CopyOnWriteArrayList<>();
        List<Throwable> failures = new CopyOnWriteArrayList<>();
        Thread[] threads = new Thread[4];
        for (int t = 0; t < threads.length; t++) {
            final int threadIndex = t;
            threads[t] = new Thread(() -> {
                try {
                    for (int n = 0; n < 50; n++) {
                        StubSession stub = new StubSession("c-" + threadIndex + "-" + n,
                                now + threadIndex * 1000L + n, false);
                        stubs.add(stub);
                        concurrent.register(stub);
                    }
                } catch (Throwable e) {
                    failures.add(e);
                }
            }, "probe-registry-" + t);
            threads[t].setDaemon(true);
            threads[t].start();
        }
        for (Thread thread : threads) {
            thread.join(10000L);
        }
        check("concurrent registry has no failures", failures.isEmpty());
        check("concurrent registry respects the limit", concurrent.size() <= 8);
        concurrent.closeAll();
        check("concurrent registry empties after closeAll", concurrent.size() == 0);
        check("concurrent registry closes every stub",
                stubs.stream().allMatch(stub -> stub.closeCalls() > 0));
    }

    /**
     * 回放缓冲边界：恰好装满、零头、延迟截断。
     */
    private static void outputBoundaryUnit() {
        CmdOutput exact = new CmdOutput(3, 3);
        for (int i = 0; i < 3; i++) {
            exact.append("e" + i);
        }
        check("exact capacity does not truncate", exact.size() == 3 && !exact.truncated()
                && exact.lines().equals(List.of("e0", "e1", "e2")));

        CmdOutput tailOnly = new CmdOutput(0, 2);
        for (int i = 0; i < 3; i++) {
            tailOnly.append("t" + i);
        }
        check("zero head keeps only tail", tailOnly.lines().equals(List.of("t1", "t2"))
                && tailOnly.truncated());

        CmdOutput lateTruncate = new CmdOutput(1, 5);
        for (int i = 0; i < 6; i++) {
            lateTruncate.append("l" + i);
        }
        check("filling the tail is not truncation", !lateTruncate.truncated() && lateTruncate.size() == 6);
        lateTruncate.append("l6");
        check("tail overflow marks truncation", lateTruncate.truncated()
                && lateTruncate.lines().equals(List.of("l0", "l2", "l3", "l4", "l5", "l6")));

        boolean immutableLines = false;
        try {
            lateTruncate.lines().add("x");
        } catch (UnsupportedOperationException e) {
            immutableLines = true;
        }
        check("replay lines are immutable", immutableLines);

        boolean immutableHead = false;
        try {
            lateTruncate.head(1).add("x");
        } catch (UnsupportedOperationException e) {
            immutableHead = true;
        }
        check("replay head is immutable", immutableHead);

        check("truncated replay text joins retained lines",
                lateTruncate.text().equals(String.join("\n", lateTruncate.lines())));
    }

    /**
     * 启动参数边界：负数拒绝、零超时、饱和换算、空编码回退。
     */
    private static void optionsValidationUnit() {
        boolean badLimits = false;
        try {
            CmdOptions.none().withOutputLimits(-1, 0);
        } catch (IllegalArgumentException e) {
            badLimits = true;
        }
        check("negative replay limit is rejected", badLimits);

        boolean badTimeout = false;
        try {
            CmdOptions.none().withTimeout(-1L);
        } catch (IllegalArgumentException e) {
            badTimeout = true;
        }
        check("negative timeout is rejected", badTimeout);
        check("zero timeout means no timeout", !CmdOptions.timeout(0L).hasTimeout());
        check("saturated timeout stays positive",
                CmdOptions.timeout(Long.MAX_VALUE, TimeUnit.DAYS).timeoutMillis() > 0);
        check("null charset falls back", CmdOptions.none().withCharset(null).charset() != null);
    }

    /**
     * 字符串与数组入口的退出码一致，null 字符串走终态失败。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void openParity(ProcessCmdExecutor executor) throws Exception {
        CmdSession stringSession = executor.open("exit 3", CmdOptions.none());
        CmdSession arraySession = executor.open(shell("exit 3"), CmdOptions.none());
        check("string open keeps exit code", stringSession.await().getExitCode() == 3);
        check("array open keeps exit code", arraySession.await().getExitCode() == 3);
        check("string session exposes its command", "exit 3".equals(stringSession.command()));
        remove(stringSession);
        remove(arraySession);

        CmdSession nullCommand = executor.open((String) null, CmdOptions.none());
        check("null string command is a terminal failure",
                nullCommand.state().isTerminal()
                        && Integer.valueOf(CmdResult.EXIT_CODE_ERROR).equals(nullCommand.exitCode()));
        remove(nullCommand);
    }

    /**
     * 会话标识与命令回显。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void sessionIdentity(ProcessCmdExecutor executor) throws Exception {
        CmdSession session = executor.open(shell("exit 0"), CmdOptions.none());
        String id = session.id();
        boolean valid = id.length() == 36;
        try {
            UUID.fromString(id);
        } catch (IllegalArgumentException e) {
            valid = false;
        }
        check("session id is a uuid", valid);
        check("session command is not empty", !session.command().isEmpty());
        session.await();
        remove(session);
    }

    /**
     * 监听器在读取线程内关闭会话：允许阻塞到排空上限，但不能死锁。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void reentrantClose(ProcessCmdExecutor executor) throws Exception {
        CmdSession session = executor.open(delayedLines("line"), CmdOptions.none());
        AtomicBoolean closed = new AtomicBoolean();
        session.onOutput(line -> {
            if (closed.compareAndSet(false, true)) {
                session.close(false);
            }
        });
        check("reentrant close reaches terminal", session.awaitTermination(30L, TimeUnit.SECONDS));
        check("reentrant close kills the process", !session.isAlive());
        check("reentrant listener observed output", closed.get());
        remove(session);
    }

    /**
     * 标准输入写入被阻塞时关闭：写入线程不能拖住 close。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void stdinFloodClose(ProcessCmdExecutor executor) throws Exception {
        CmdSession session = executor.open(sleep(30), CmdOptions.none().withStdin("x".repeat(1000000)));
        Thread.sleep(200L);
        long begin = System.currentTimeMillis();
        session.close(false);
        long elapsed = System.currentTimeMillis() - begin;
        check("close returns with a blocked stdin writer", elapsed < 5000L);
        check("close kills process with a blocked stdin writer", !session.isAlive());
        remove(session);
    }

    /**
     * 长 UTF-8 行跨管道分片读取：多字节字符不能被拆坏。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void unicodeLongLine(ProcessCmdExecutor executor) throws Exception {
        int length = 10000;
        CmdSession session = executor.open(helper("unicodeLong", String.valueOf(length)),
                CmdOptions.none().withCharset(StandardCharsets.UTF_8));
        session.await();
        check("long utf-8 line stays one line", session.stdout().size() == 1);
        String line = session.stdout().lines().get(0);
        check("long utf-8 line keeps its length", line.length() == length);
        check("long utf-8 line keeps its content", line.startsWith("中") && line.endsWith("中"));
        remove(session);
    }

    /**
     * 中断状态下的 close：必须仍然等到进程退出，并恢复中断标记。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void interruptClose(ProcessCmdExecutor executor) throws Exception {
        CmdSession session = executor.open(sleep(30), CmdOptions.none());
        AtomicBoolean failed = new AtomicBoolean();
        AtomicBoolean interrupted = new AtomicBoolean();
        Thread closer = new Thread(() -> {
            Thread.currentThread().interrupt();
            try {
                session.close(true);
            } catch (Throwable t) {
                failed.set(true);
            }
            interrupted.set(Thread.currentThread().isInterrupted());
        }, "probe-interrupt-close");
        closer.setDaemon(true);
        closer.start();
        closer.join(10000L);
        check("interrupting close still kills the process", !session.isAlive());
        check("interrupting close preserves the flag", interrupted.get());
        check("interrupting close does not throw", !failed.get());
        remove(session);
    }

    /**
     * 会话工作线程必须是守护线程，不能阻止 JVM 退出。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void daemonThreads(ProcessCmdExecutor executor) throws Exception {
        CmdSession session = executor.open(sleep(30), CmdOptions.none());
        Thread.sleep(200L);
        List<Thread> sessionThreads = Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> thread.getName().startsWith("cmd-session-"))
                .toList();
        check("session threads are daemon",
                !sessionThreads.isEmpty() && sessionThreads.stream().allMatch(Thread::isDaemon));
        session.close(false);
        remove(session);
    }

    /**
     * 空行：计数、内容与文本拼接。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void emptyLines(ProcessCmdExecutor executor) throws Exception {
        CmdSession session = executor.open(shell(isWindows() ? "echo.& echo." : "printf '\\n\\n'"),
                CmdOptions.none());
        session.await();
        check("blank lines are counted", session.stdout().size() == 2);
        check("blank lines stay empty", session.stdout().lines().equals(List.of("", "")));
        check("blank line replay joins with newline", session.stdout().text().equals("\n"));
        remove(session);
    }

    /**
     * GBK 输出：非 UTF-8 编码按配置解码。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void gbkEncoding(ProcessCmdExecutor executor) throws Exception {
        CmdSession session = executor.open(helper("gbk"),
                CmdOptions.none().withCharset(Charset.forName("GBK")));
        session.await();
        check("gbk output is decoded", session.stdout().lines().equals(List.of("中文GBK")));
        remove(session);
    }

    /**
     * execute 的空值/空数组入口统一返回错误码。
     *
     * @param executor 执行器
     */
    private static void nullInputs(ProcessCmdExecutor executor) {
        CmdResult nullString = executor.execute((String) null);
        CmdResult emptyString = executor.execute("");
        CmdResult nullArray = executor.execute((String[]) null);
        CmdResult emptyArray = executor.execute(new String[0]);
        check("execute rejects null and empty commands",
                nullString.getExitCode() == CmdResult.EXIT_CODE_ERROR
                        && emptyString.getExitCode() == CmdResult.EXIT_CODE_ERROR
                        && nullArray.getExitCode() == CmdResult.EXIT_CODE_ERROR
                        && emptyArray.getExitCode() == CmdResult.EXIT_CODE_ERROR);
    }

    /**
     * 全局注册表跨执行器生效。
     *
     * @param executor 执行器
     * @throws Exception 验收失败
     */
    private static void crossExecutorRegistry(ProcessCmdExecutor executor) throws Exception {
        ProcessCmdExecutor second = new ProcessCmdExecutor();
        try {
            CmdSession left = executor.open(sleep(30), CmdOptions.none());
            CmdSession right = second.open(sleep(30), CmdOptions.none());
            CmdSessions.instance().closeAll();
            check("closeAll covers all executors", !left.isAlive() && !right.isAlive());
        } finally {
            second.close();
        }
    }

    /**
     * 记录一条断言。
     *
     * @param name      断言名称
     * @param condition 是否通过
     */
    private static void check(String name, boolean condition) {
        checks++;
        if (!condition) {
            FAILURES.add(name);
        }
        System.out.println((condition ? "PASS " : "FAIL ") + name);
    }

    /**
     * 当前平台是否为 Windows。
     *
     * @return Windows 返回 {@code true}
     */
    private static boolean isWindows() {
        return System.getProperty("os.name").toLowerCase().contains("win");
    }

    /**
     * 构造平台对应的 Shell 参数数组。
     *
     * @param script Shell 脚本
     * @return 参数数组
     */
    private static String[] shell(String script) {
        return isWindows()
                ? new String[]{"cmd.exe", "/c", script}
                : new String[]{"/bin/sh", "-c", script};
    }

    /**
     * 构造「延迟后输出多行」的脚本，保证监听器注册后才产生输出。
     *
     * @param texts 行内容
     * @return 参数数组
     */
    private static String[] delayedLines(String... texts) {
        StringBuilder script = new StringBuilder(isWindows()
                ? "ping -n 2 127.0.0.1 >NUL & " : "sleep 1; ");
        String separator = isWindows() ? " & " : "; ";
        for (int i = 0; i < texts.length; i++) {
            if (i > 0) {
                script.append(separator);
            }
            script.append("echo ").append(texts[i]);
        }
        return shell(script.toString());
    }

    /**
     * 构造输出指定行数的脚本。
     *
     * @param count 行数
     * @return 参数数组
     */
    private static String[] numberedLines(int count) {
        if (isWindows()) {
            return shell("for /l %i in (1,1," + count + ") do @echo line%i");
        }
        return shell("i=1; while [ $i -le " + count + " ]; do echo line$i; i=$((i+1)); done");
    }

    /**
     * 构造「父进程先退出、孙进程继续存活」的脚本。
     *
     * @param grandchildSeconds 孙进程存活秒数
     * @param parentSeconds     直接子进程存活秒数
     * @return 参数数组
     */
    private static String[] orphanTree(long grandchildSeconds, long parentSeconds) {
        if (isWindows()) {
            return shell("start /b ping -n " + (grandchildSeconds + 1L) + " 127.0.0.1 >NUL"
                    + " & ping -n " + (parentSeconds + 1L) + " 127.0.0.1 >NUL");
        }
        return shell("sleep " + grandchildSeconds + " >/dev/null 2>&1 & sleep " + parentSeconds);
    }

    /**
     * 取回放行的去尾空白副本（原生 echo 在分隔符前会留下空格）。
     *
     * @param output 回放缓冲
     * @return 去尾空白后的行
     */
    private static List<String> trimmedLines(CmdOutput output) {
        return output.lines().stream().map(String::trim).toList();
    }

    /**
     * 轮询等待条件成立。
     *
     * @param condition     条件
     * @param timeoutMillis 超时毫秒数
     * @return 条件成立返回 {@code true}
     * @throws InterruptedException 等待被中断
     */
    private static boolean waitUntil(BooleanSupplier condition, long timeoutMillis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(100L);
        }
        return condition.getAsBoolean();
    }

    /**
     * 构造长时间运行的命令。
     *
     * @param seconds 期望持续秒数
     * @return 参数数组
     */
    private static String[] sleep(long seconds) {
        return isWindows()
                ? shell("ping -n " + (seconds + 1L) + " 127.0.0.1 >NUL")
                : shell("sleep " + seconds);
    }

    /**
     * 构造长时间运行的命令字符串（供 execute 使用）。
     *
     * @param seconds 期望持续秒数
     * @return 命令字符串
     */
    private static String sleepScript(long seconds) {
        return isWindows() ? "ping -n " + (seconds + 1L) + " 127.0.0.1 >NUL" : "sleep " + seconds;
    }

    /**
     * 构造运行验收辅助类的子 JVM 命令数组。
     *
     * @param args 辅助类参数，第一个为模式
     * @return 命令数组
     */
    private static String[] helper(String... args) {
        String javaBin = System.getProperty("java.home") + File.separator + "bin" + File.separator + "java";
        StringBuilder classpath = new StringBuilder();
        for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
            if (classpath.length() > 0) {
                classpath.append(File.pathSeparator);
            }
            classpath.append(new File(entry).getAbsolutePath());
        }
        String[] command = new String[args.length + 4];
        command[0] = javaBin;
        command[1] = "-cp";
        command[2] = classpath.toString();
        command[3] = StreamHelper.class.getName();
        System.arraycopy(args, 0, command, 4, args.length);
        return command;
    }

    /**
     * 构造同时输出 stdout 与 stderr 的原生命令，避免为通道测试启动子 JVM。
     *
     * @return 参数数组
     */
    private static String[] nativeMixed() {
        return shell(isWindows()
                ? "echo out-1 & echo err-1 1>&2 & echo out-2 & echo err-2 1>&2"
                : "echo out-1; echo err-1 1>&2; echo out-2; echo err-2 1>&2");
    }

    /**
     * 构造打印当前工作目录的命令。
     *
     * @return Shell 脚本
     */
    private static String printDirectoryCommand() {
        return isWindows() ? "cd" : "pwd";
    }

    /**
     * 构造输出自定义变量与 PATH 是否存在的脚本。
     *
     * @return Shell 脚本
     */
    private static String environmentScript() {
        return isWindows()
                ? "echo [%CMD_PROBE%] & if defined PATH (echo PATH-SET) else (echo PATH-UNSET)"
                : "echo \"[$CMD_PROBE]\"; if [ -n \"$PATH\" ]; then echo PATH-SET; else echo PATH-UNSET; fi";
    }

    /**
     * 统计会话工作线程数量（排除执行器常驻的看门狗线程）。
     *
     * @return 线程数
     */
    private static long countSessionThreads() {
        return Thread.getAllStackTraces().keySet().stream()
                .map(Thread::getName)
                .filter(name -> name.startsWith("cmd-session-"))
                .filter(name -> !name.startsWith("cmd-session-watchdog"))
                .count();
    }

    /**
     * 从全局注册表移除会话。
     *
     * @param session 会话
     */
    private static void remove(CmdSession session) {
        CmdSessions.instance().remove(session.id());
    }

    /**
     * 注册表验收用的内存会话：不拉起进程，只暴露状态、结果与关闭计数。
     */
    private static final class StubSession implements CmdSession {

        private final String id;

        private final long startTime;

        private final long endTime;

        private final AtomicInteger closeCalls = new AtomicInteger();

        private final CompletableFuture<CmdResult> completion = new CompletableFuture<>();

        private final CmdOutput stdout = new CmdOutput(1, 1);

        private final CmdOutput stderr = new CmdOutput(1, 1);

        private volatile boolean terminal;

        StubSession(String id, long startTime, boolean terminal) {
            this.id = id;
            this.startTime = startTime;
            this.endTime = startTime + 1L;
            this.terminal = terminal;
            if (terminal) {
                completion.complete(result());
            }
        }

        /**
         * 关闭调用次数。
         *
         * @return 调用次数
         */
        int closeCalls() {
            return closeCalls.get();
        }

        /**
         * 构造结果快照。
         *
         * @return 结果
         */
        private CmdResult result() {
            return CmdResult.builder()
                    .exitCode(0)
                    .command("stub " + id)
                    .startTime(startTime)
                    .endTime(endTime)
                    .timeout(false)
                    .build();
        }

        /**
         * Id
         */
        @Override
        public String id() {
            return id;
        }

        /**
         * Command
         */
        @Override
        public String command() {
            return "stub " + id;
        }

        /**
         * Pid
         */
        @Override
        public long pid() {
            return -1L;
        }

        /**
         * State
         */
        @Override
        public CmdSessionState state() {
            return terminal ? CmdSessionState.CLOSED : CmdSessionState.RUNNING;
        }

        /**
         * IsAlive
         */
        @Override
        public boolean isAlive() {
            return false;
        }

        /**
         * TreeAlive
         */
        @Override
        public boolean treeAlive() {
            return false;
        }

        /**
         * ExitCode
         */
        @Override
        public Integer exitCode() {
            return terminal ? Integer.valueOf(0) : null;
        }

        /**
         * StartTimeMillis
         */
        @Override
        public long startTimeMillis() {
            return startTime;
        }

        /**
         * EndTimeMillis
         */
        @Override
        public long endTimeMillis() {
            return terminal ? endTime : 0L;
        }

        /**
         * Stdout
         */
        @Override
        public CmdOutput stdout() {
            return stdout;
        }

        /**
         * Stderr
         */
        @Override
        public CmdOutput stderr() {
            return stderr;
        }

        /**
         * OnOutput
         */
        @Override
        public void onOutput(Consumer<CmdOutputLine> listener) {
            // 内存会话没有输出
        }

        /**
         * Completion
         */
        @Override
        public CompletableFuture<CmdResult> completion() {
            return completion;
        }

        /**
         * Await
         */
        @Override
        public CmdResult await() throws InterruptedException {
            if (!terminal) {
                close(false);
            }
            return result();
        }

        /**
         * AwaitTermination
         */
        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) {
            return true;
        }

        /**
         * ToResult
         */
        @Override
        public CmdResult toResult() {
            return terminal ? result() : null;
        }

        /**
         * 关闭会话（内存会话直接置终态）
         */
        @Override
        public void close() {
            close(false);
        }

        /**
         * Close
         */
        @Override
        public void close(boolean graceful) {
            closeCalls.incrementAndGet();
            if (!terminal) {
                terminal = true;
                completion.complete(result());
            }
        }
    }

    /**
     * 验收辅助进程：用固定字节/行序列产生可断言的输出与退出码。
     */
    public static final class StreamHelper {

        private StreamHelper() {
        }

        /**
         * 辅助进程入口。
         *
         * @param args 模式与参数
         * @throws Exception 执行失败
         */
        public static void main(String[] args) throws Exception {
            String mode = args[0];
            switch (mode) {
                case "control":
                    System.out.print("prog 10%\rprog 50%\rprog 100%\n");
                    System.out.print("abc\bX\n");
                    System.out.print("no-newline-at-eof");
                    break;
                case "unicode":
                    System.out.write("中文输出\n".getBytes(StandardCharsets.UTF_8));
                    break;
                case "unicodeLong":
                    int unicodeLength = Integer.parseInt(args[1]);
                    System.out.write(("中".repeat(unicodeLength) + "\n").getBytes(StandardCharsets.UTF_8));
                    break;
                case "gbk":
                    System.out.write("中文GBK\n".getBytes(Charset.forName("GBK")));
                    break;
                case "flood":
                    int count = Integer.parseInt(args[1]);
                    for (int i = 0; i < count; i++) {
                        System.out.println("line" + i);
                    }
                    break;
                case "longline":
                    System.out.println("x".repeat(Integer.parseInt(args[1])));
                    break;
                case "stdin":
                    System.out.write(System.in.readAllBytes());
                    break;
                default:
                    System.err.println("unknown mode: " + mode);
                    System.exit(2);
            }
            System.out.flush();
            System.err.flush();
        }
    }
}
