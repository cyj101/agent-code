package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.policy.CommandGuard;
import cn.edu.sit.agent.policy.PathGuard;
import cn.edu.sit.agent.runtime.CancellationContext;
import cn.edu.sit.agent.util.Json;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.InterruptedIOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class ExecuteCommandTool implements Tool
{
    private static final int CAPTURE_CHARS = 2_000_000;
    private final PathGuard guard;
    private final Duration timeout;

    public ExecuteCommandTool(PathGuard guard)
    {
        this(guard, Duration.ofSeconds(60));
    }

    public ExecuteCommandTool(PathGuard guard, Duration timeout)
    {
        this.guard = guard;
        if (timeout.isNegative() || timeout.isZero() || timeout.compareTo(Duration.ofSeconds(60)) > 0)
        {
            throw new IllegalArgumentException("Timeout must be within (0, 60s]");
        }
        this.timeout = timeout;
    }

    @Override
    public String name()
    {
        return "execute_command";
    }

    @Override
    public String description()
    {
        return "在项目内工作目录执行短时命令；Windows 使用 cmd，最长 60 秒，返回退出码";
    }

    @Override
    public JsonNode parameters()
    {
        return Json.parseUnchecked("""
                {"type":"object","properties":{"command":{"type":"string","minLength":1},
                 "cwd":{"type":"string","minLength":1}},"required":["command"],"additionalProperties":false}
                """);
    }

    @Override
    public java.nio.file.Path approvalTarget(Map<String, Object> args) throws ToolException
    {
        CommandGuard.check((String) args.get("command"));
        var cwd = guard.resolveSafe((String) args.getOrDefault("cwd", "."));
        if (!Files.isDirectory(cwd))
        {
            throw new ToolException(ToolExecutionResult.Error.INVALID_ARGUMENT, "命令工作目录不存在或不是目录");
        }
        return cwd;
    }

    @Override
    public String execute(Map<String, Object> args) throws Exception
    {
        String command = (String) args.get("command");
        var cwd = approvalTarget(args);
        boolean windows = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");
        // /s strips one outer quote pair: retain quotes around executable paths and arguments.
        ProcessBuilder builder = windows ? new ProcessBuilder("cmd.exe", "/d", "/s", "/c", "\"" + command + "\"")
                : new ProcessBuilder("/bin/sh", "-c", command);
        builder.directory(cwd.toFile()).redirectErrorStream(true);
        builder.environment().keySet().removeIf(ExecuteCommandTool::sensitive);
        CancellationContext.throwIfCancelled();
        Process process = builder.start();
        var readerExecutor = Executors.newSingleThreadExecutor(task ->
        {
            Thread thread = new Thread(task, "agent-command-output");
            thread.setDaemon(true);
            return thread;
        });
        try (var ignored = CancellationContext.onCancel(() -> terminate(process)))
        {
            CancellationContext.throwIfCancelled();
            process.getOutputStream().close();
            var captured = readerExecutor.submit(() -> capture(process));
            long deadline = System.nanoTime() + timeout.toNanos();
            boolean timedOut = false;
            while (!process.waitFor(50, TimeUnit.MILLISECONDS))
            {
                CancellationContext.throwIfCancelled();
                if (System.nanoTime() - deadline >= 0)
                {
                    timedOut = true;
                    terminate(process);
                    break;
                }
            }
            CancellationContext.throwIfCancelled();
            String output;
            try
            {
                output = captured.get(2, TimeUnit.SECONDS);
            } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e)
            {
                output = "(输出读取未完成，完整输出未保存)";
            }
            CancellationContext.throwIfCancelled();
            if (timedOut)
            {
                throw new ToolException(ToolExecutionResult.Error.TIMEOUT, "命令执行超时，已请求终止进程树\n" + output);
            }
            int code = process.exitValue();
            String result = "命令执行完成 (exit code: " + code + ")\n" + output;
            if (code != 0)
            {
                throw new ToolException(ToolExecutionResult.Error.NON_ZERO_EXIT, result);
            }
            return result;
        } catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("命令执行被中断，结果未确认");
        } finally
        {
            terminate(process);
            try
            {
                process.getInputStream().close();
            } catch (IOException ignored)
            {
            }
            readerExecutor.shutdownNow();
        }
    }

    private static String capture(Process process) throws IOException
    {
        Charset charset = Charset.forName(System.getProperty("native.encoding", Charset.defaultCharset().name()));
        StringBuilder output = new StringBuilder();
        boolean truncated = false;
        try (var reader = new InputStreamReader(process.getInputStream(), charset))
        {
            char[] buffer = new char[4096];
            int read;
            while ((read = reader.read(buffer)) != -1)
            {
                int keep = Math.min(read, CAPTURE_CHARS - output.length());
                if (keep > 0)
                {
                    output.append(buffer, 0, keep);
                }
                truncated |= keep < read;
            }
        }
        if (truncated)
        {
            if (!output.isEmpty() && Character.isHighSurrogate(output.charAt(output.length() - 1)))
            {
                output.setLength(output.length() - 1);
            }
            output.append("\n...(超过命令捕获上限的部分未保存)");
        }
        return output.toString();
    }

    private static boolean sensitive(String name)
    {
        String key = name.toUpperCase(Locale.ROOT);
        return key.endsWith("_API_KEY") || key.endsWith("_TOKEN") || key.endsWith("_SECRET")
                || key.endsWith("_PASSWORD") || key.contains("PRIVATE_KEY") || key.equals("AUTHORIZATION");
    }

    private static void terminate(Process process)
    {
        process.descendants().forEach(child ->
        {
            try
            {
                child.destroyForcibly();
            } catch (RuntimeException ignored)
            {
            }
        });
        if (process.isAlive())
        {
            process.destroyForcibly();
        }
    }
}
