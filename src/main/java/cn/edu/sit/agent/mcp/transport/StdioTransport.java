package cn.edu.sit.agent.mcp.transport;

import cn.edu.sit.agent.mcp.jsonrpc.JsonRpcClient;
import cn.edu.sit.agent.runtime.CancellationContext;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

public final class StdioTransport implements McpTransport {
    private static final Set<String> BASE_ENV = Set.of("PATH", "PATHEXT", "SYSTEMROOT", "WINDIR", "COMSPEC",
            "TEMP", "TMP", "TMPDIR", "HOME", "USERPROFILE", "APPDATA", "LOCALAPPDATA", "LANG", "LC_ALL");
    private final List<String> command;
    private final Path directory;
    private final Map<String, String> environment;
    private final Runnable stderrNotice;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final ThreadPoolExecutor writer = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(16), action -> daemon(action, "mcp-stdio-writer"));
    private final Thread shutdown = new Thread(this::close, "mcp-stdio-shutdown");
    private volatile Process process;
    private Consumer<IOException> onDisconnect;

    public StdioTransport(List<String> command, Path directory, Map<String, String> environment, Runnable stderrNotice) {
        this.command = List.copyOf(command);
        this.directory = directory;
        this.environment = Map.copyOf(environment);
        this.stderrNotice = stderrNotice;
    }

    @Override public synchronized void start(Consumer<JsonNode> receive, Consumer<IOException> disconnect) throws IOException {
        if (closed.get() || process != null) throw new IOException("MCP stdio 连接不能重复启动。");
        onDisconnect = disconnect;
        var builder = new ProcessBuilder(command).directory(directory.toFile());
        builder.environment().keySet().removeIf(name -> !BASE_ENV.contains(name.toUpperCase(Locale.ROOT)));
        builder.environment().putAll(environment);
        try {
            Process child = builder.start();
            process = child;
            Runtime.getRuntime().addShutdownHook(shutdown);
            daemon(() -> readStdout(child, receive), "mcp-stdio-reader").start();
            daemon(() -> drainStderr(child), "mcp-stdio-stderr").start();
        } catch (IOException | RuntimeException failure) {
            close();
            throw new IOException("无法启动配置的 MCP 子进程。");
        }
    }

    private void readStdout(Process child, Consumer<JsonNode> receive) {
        try (var input = new BufferedInputStream(child.getInputStream())) {
            for (byte[] line; (line = Frames.line(input, Frames.MAX_BYTES)) != null; ) receive.accept(Frames.decode(line));
        } catch (IOException | RuntimeException failure) {
            // The child may write credentials or unrelated text to stdout. Keep diagnostics generic.
        } finally {
            close();
        }
    }

    private void drainStderr(Process child) {
        try (var input = child.getErrorStream()) {
            byte[] bytes = new byte[4096];
            if (input.read(bytes) == -1) return;
            stderrNotice.run();
            while (input.read(bytes) != -1) { }
        } catch (IOException ignored) { }
    }

    @Override public void send(JsonNode message, long deadline) throws IOException {
        Process child = process;
        if (!isOpen()) throw new IOException("MCP stdio 连接已关闭。");
        byte[] bytes = Frames.encode(message);
        var write = new FutureTask<Void>(() -> {
            var stream = child.getOutputStream();
            stream.write(bytes);
            stream.write('\n');
            stream.flush();
            return null;
        });
        try (var cancel = CancellationContext.onCancel(() -> write.cancel(true))) {
            CancellationContext.throwIfCancelled();
            JsonRpcClient.remaining(deadline);
            writer.execute(write);
            write.get(JsonRpcClient.remaining(deadline), TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            close();
            throw new InterruptedIOException("MCP stdio 写入已取消。");
        } catch (CancellationException cancelled) {
            if (!writer.remove(write)) close(); // An interrupted write may have sent a partial frame.
            CancellationContext.throwIfCancelled();
            throw new IOException("MCP stdio 连接在写入时关闭。");
        } catch (TimeoutException | SocketTimeoutException timeout) {
            if (!writer.remove(write)) close();
            throw new SocketTimeoutException("MCP stdio 写入超时。");
        } catch (ExecutionException | RejectedExecutionException failure) {
            close();
            throw new IOException("MCP stdio 写入失败。");
        } finally {
            write.cancel(true);
            writer.remove(write);
        }
    }

    @Override public boolean isOpen() { return !closed.get() && process != null && process.isAlive(); }

    @Override public synchronized void close() {
        if (!closed.compareAndSet(false, true)) return;
        if (onDisconnect != null) onDisconnect.accept(new IOException("MCP stdio 连接已关闭或收到无效协议消息。"));
        boolean writerIdle = writer.getActiveCount() == 0;
        for (Runnable waiting : writer.shutdownNow()) if (waiting instanceof Future<?> future) future.cancel(false);
        Process child = process;
        if (child != null) {
            var descendants = child.descendants().toList();
            if (writerIdle) {
                try { child.getOutputStream().close(); } catch (IOException ignored) { }
                waitFor(child, 200);
            }
            descendants.forEach(handle -> {
                try { handle.destroyForcibly(); } catch (RuntimeException ignored) { }
            });
            if (child.isAlive()) child.destroyForcibly();
            waitFor(child, 400);
            try { child.getInputStream().close(); } catch (IOException ignored) { }
            try { child.getErrorStream().close(); } catch (IOException ignored) { }
            try { child.getOutputStream().close(); } catch (IOException ignored) { }
        }
        try { Runtime.getRuntime().removeShutdownHook(shutdown); }
        catch (IllegalStateException ignored) { }
    }

    private static void waitFor(Process child, int millis) {
        try { child.waitFor(millis, TimeUnit.MILLISECONDS); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }

    private static Thread daemon(Runnable action, String name) {
        Thread thread = new Thread(action, name);
        thread.setDaemon(true);
        return thread;
    }
}
