package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.policy.PathGuard;
import cn.edu.sit.agent.util.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/** Output stays recoverable inside the project; exemptions prevent recursive offloading. */
public final class ToolResultOffloader {
    public static final int DEFAULT_THRESHOLD = 32_000;
    private final PathGuard guard;
    private final int threshold;
    private final String session = "session-" + UUID.randomUUID();
    private final AtomicInteger sequence = new AtomicInteger();

    public ToolResultOffloader(PathGuard guard) { this(guard, DEFAULT_THRESHOLD); }
    public ToolResultOffloader(PathGuard guard, int threshold) {
        this.guard = java.util.Objects.requireNonNull(guard);
        if (threshold < 100) { throw new IllegalArgumentException("Offload threshold too small"); }
        this.threshold = threshold;
    }

    public ToolExecutionResult apply(ToolExecutionResult result) {
        int limit = "execute_command".equals(result.name()) ? Math.min(8000, threshold) : threshold;
        if (result.content().length() <= limit || exempt(result)) { return result; }
        String summary;
        try {
            Path outputRoot = guard.resolveSafe(".agent/tool-outputs");
            Files.createDirectories(outputRoot);
            outputRoot = guard.resolveSafe(".agent/tool-outputs");
            Path ignore = guard.resolveSafe(outputRoot.resolve(".gitignore").toString());
            if (Files.notExists(ignore)) {
                try { Files.writeString(ignore, "*\n", StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.CREATE_NEW); }
                catch (java.nio.file.FileAlreadyExistsException ignored) { }
            }
            String name = result.name().replaceAll("[^A-Za-z0-9_-]", "_");
            name = name.substring(0, Math.min(name.length(), 60));
            String relative = ".agent/tool-outputs/" + session + "/" + sequence.incrementAndGet() + "-" + name + ".txt";
            Path file = guard.resolveSafe(relative);
            Files.createDirectories(guard.resolveSafe(file.getParent().toString()));
            file = guard.resolveSafe(relative);
            Files.writeString(file, result.content(), StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.CREATE_NEW);
            summary = "[工具输出已转存，以下仅为预览]\n文件: " + relative
                    + "\n原始大小: " + result.content().length() + " 字符"
                    + "\n读回: read_file {\"path\":\"" + relative + "\",\"offset\":1,\"limit\":200}"
                    + "\n--- 开头预览 ---\n" + head(result.content(), 2000)
                    + "\n--- 结尾预览 ---\n" + tail(result.content(), 800);
        } catch (IOException | RuntimeException e) {
            summary = head(result.content(), Math.min(limit, 2000))
                    + "\n...(输出转存失败，以上仅为截断预览，完整内容未保存)";
        }
        return new ToolExecutionResult(result.id(), result.name(), result.argumentsJson(), summary, result.error());
    }

    private boolean exempt(ToolExecutionResult result) {
        if (!"read_file".equals(result.name())) { return false; }
        try {
            var args = Json.parse(result.argumentsJson());
            if (args.hasNonNull("offset") || args.hasNonNull("limit")) { return true; }
            Path target = guard.resolveSafe(args.path("path").asText());
            return target.startsWith(guard.resolveSafe(".agent/tool-outputs"));
        } catch (IOException | RuntimeException invalid) {
            return false;
        }
    }

    private static String head(String value, int limit) {
        int end = Math.min(value.length(), limit);
        if (end > 0 && Character.isHighSurrogate(value.charAt(end - 1))) { end--; }
        return value.substring(0, end);
    }
    private static String tail(String value, int limit) {
        int start = Math.max(0, value.length() - limit);
        if (start < value.length() && Character.isLowSurrogate(value.charAt(start))) { start++; }
        return value.substring(start);
    }
}
