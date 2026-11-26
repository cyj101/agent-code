package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.llm.ToolCall;
import cn.edu.sit.agent.policy.PathGuard;
import cn.edu.sit.agent.runtime.CancellationContext;
import cn.edu.sit.agent.runtime.CancellationToken;
import cn.edu.sit.agent.util.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ExecuteCommandToolTest {
    @TempDir Path root;

    @Test
    void successfulAndNonzeroExitsHaveTruthfulStatus() throws Exception {
        ToolRegistry registry = ToolRegistry.forProject(root);
        var success = execute(registry, command("unicode"));
        assertTrue(success.successful(), success.content());
        assertTrue(success.content().contains("中文-输出"), success.content());
        assertTrue(success.content().contains("exit code: 0"));
        var failure = execute(registry, command("fail"));
        assertEquals(ToolExecutionResult.Error.NON_ZERO_EXIT, failure.error());
        assertTrue(failure.content().contains("exit code: 7"));
        assertTrue(failure.content().contains("expected-error"));
    }

    @Test
    void largeOutputIsCapturedWithoutDeadlockAndFullySaved() throws Exception {
        var output = execute(ToolRegistry.forProject(root), command("large"));
        assertTrue(output.successful(), output.content());
        var matcher = java.util.regex.Pattern.compile("(?m)^文件: (.+)$").matcher(output.content());
        assertTrue(matcher.find(), output.content());
        String saved = Files.readString(root.resolve(matcher.group(1)));
        assertTrue(saved.contains("x".repeat(10000)));
        assertTrue(saved.contains("END"));
    }

    @Test
    void timeoutIsFailureAndCwdEscapeIsRejected() throws Exception {
        var registry = new ToolRegistry();
        registry.register(new ExecuteCommandTool(new PathGuard(root), Duration.ofMillis(300)));
        assertEquals(ToolExecutionResult.Error.TIMEOUT, execute(registry, command("sleep", root.resolve("timeout-pid").toString())).error());
        var rejected = ToolRegistry.forProject(root).execute(new ToolCall("id", "execute_command",
                Json.write(Map.of("command", "echo ok", "cwd", ".."))));
        assertEquals(ToolExecutionResult.Error.PERMISSION, rejected.error());
    }

    @Test
    void quotedWorkingDirectoryWithSpacesWorksAndCaptureOverflowIsExplicit() throws Exception {
        Files.createDirectory(root.resolve("folder with spaces"));
        ToolRegistry registry = ToolRegistry.forProject(root);
        var quoted = registry.execute(new ToolCall("id", "execute_command",
                Json.write(Map.of("command", command("unicode"), "cwd", "folder with spaces"))));
        assertTrue(quoted.successful(), quoted.content());
        var oversized = execute(registry, command("huge"));
        assertTrue(oversized.successful(), oversized.content());
        var matcher = java.util.regex.Pattern.compile("(?m)^文件: (.+)$").matcher(oversized.content());
        assertTrue(matcher.find());
        String saved = Files.readString(root.resolve(matcher.group(1)));
        assertTrue(saved.contains("超过命令捕获上限的部分未保存"));
        assertFalse(saved.contains("UNSAVED-END"));
    }

    @Test
    void cancellationTerminatesRunningChildWithoutWaitingForTimeout() throws Exception {
        Path marker = root.resolve("pid");
        var registry = ToolRegistry.forProject(root);
        String command = command("sleep", marker.toString());
        var token = new CancellationToken();
        var executor = Executors.newSingleThreadExecutor();
        try {
            var future = executor.submit(() -> {
                try (var ignored = CancellationContext.bind(token)) {
                    return assertThrows(java.io.InterruptedIOException.class, () -> execute(registry, command));
                }
            });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!Files.exists(marker) && System.nanoTime() < deadline) { Thread.sleep(20); }
            assertTrue(Files.exists(marker), "Probe must start before cancellation");
            long pid = Long.parseLong(Files.readString(marker));
            token.cancel();
            assertNotNull(future.get(3, TimeUnit.SECONDS));
            long stopped = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false) && System.nanoTime() < stopped) { Thread.sleep(20); }
            assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false));
        } finally { token.cancel(); executor.shutdownNow(); }
    }

    private ToolExecutionResult execute(ToolRegistry registry, String command) throws Exception {
        return registry.execute(new ToolCall("id", "execute_command", Json.write(Map.of("command", command))));
    }

    private static String command(String... args) throws Exception {
        String executable = Path.of(System.getProperty("java.home"), "bin", windows() ? "java.exe" : "java").toString();
        String classpath = Path.of(Probe.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        StringBuilder command = new StringBuilder(quote(executable)).append(" -cp ").append(quote(classpath))
                .append(' ').append(quote(Probe.class.getName()));
        for (String arg : args) { command.append(' ').append(quote(arg)); }
        return command.toString();
    }
    private static boolean windows() { return System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("win"); }
    private static String quote(String argument) {
        return windows() ? "\"" + argument.replace("\"", "\"\"") + "\"" : "'" + argument.replace("'", "'\\''") + "'";
    }

    public static class Probe {
        public static void main(String[] args) throws Exception {
            switch (args[0]) {
                case "unicode" -> System.out.println("中文-输出");
                case "large" -> System.out.print("x".repeat(10000) + "\nEND\n");
                case "huge" -> System.out.print("x".repeat(2_010_000) + "UNSAVED-END");
                case "fail" -> { System.err.println("expected-error"); System.exit(7); }
                case "sleep" -> {
                    Path marker = Path.of(args[1]);
                    Path ready = marker.resolveSibling(marker.getFileName() + ".ready");
                    Files.writeString(ready, String.valueOf(ProcessHandle.current().pid()));
                    Files.move(ready, marker, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                    Thread.sleep(20_000);
                }
                default -> throw new IllegalArgumentException();
            }
        }
    }
}
