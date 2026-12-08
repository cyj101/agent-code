package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.runtime.CancellationContext;
import cn.edu.sit.agent.util.CodeFiles;
import cn.edu.sit.agent.util.Json;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.time.Duration;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.*;

final class RipgrepCodeSearchEngine implements CodeSearchEngine
{
    private static final int MAX_PATH_ARGUMENT_CHARS = 12_000;
    private static final int MAX_BATCH_FILES = 128;
    private final String executable;
    private final Duration timeout;
    private final CodeSearchEngine fallback;

    RipgrepCodeSearchEngine()
    {
        this("rg", Duration.ofSeconds(8), new JavaCodeSearchEngine(Duration.ofSeconds(8)));
    }

    RipgrepCodeSearchEngine(String executable, Duration timeout, CodeSearchEngine fallback)
    {
        this.executable = executable;
        this.timeout = timeout;
        this.fallback = fallback;
    }

    @Override
    public Result search(Request request) throws IOException, InterruptedException
    {
        Path command = findExecutable(request.guard().root());
        if (command == null) return fallback.search(request);
        long deadline = System.nanoTime() + timeout.toNanos();
        Page page = new Page(request);
        ExecutorService reader = Executors.newSingleThreadExecutor(task ->
        {
            Thread thread = new Thread(task, "code-search-rg");
            thread.setDaemon(true);
            return thread;
        });
        try
        {
            List<Path> batch = new ArrayList<>();
            int[] chars = {0};
            int unreadable = CodeFiles.walk(request.guard(), request.start(), (file, attributes) ->
            {
                if (System.nanoTime() - deadline >= 0) throw new IOException("rg 搜索超时");
                if (!request.includes(file, attributes.size())) return true;
                int length = file.toString().length() + 3;
                if (batch.size() >= MAX_BATCH_FILES || chars[0] + length > MAX_PATH_ARGUMENT_CHARS)
                {
                    runBatch(command, request, page, batch, deadline, reader);
                    batch.clear();
                    chars[0] = 0;
                    if (page.full()) return false;
                }
                batch.add(file);
                chars[0] += length;
                return true;
            });
            runBatch(command, request, page, batch, deadline, reader);
            if (unreadable > 0) page.partial("unreadable");
            return page.result("rg");
        } catch (IOException failure)
        {
            CancellationContext.throwIfCancelled();
            return fallback.search(request);
        } finally
        {
            reader.shutdownNow();
        }
    }

    private Path findExecutable(Path projectRoot)
    {
        Path provided = Path.of(executable);
        if (provided.isAbsolute()) return executableOutsideProject(provided, projectRoot);
        String program = File.separatorChar == '\\' ? executable + ".exe" : executable;
        String path = System.getenv("PATH");
        if (path == null) return null;
        for (String directory : path.split(java.util.regex.Pattern.quote(File.pathSeparator)))
        {
            try
            {
                Path entry = Path.of(directory);
                if (!entry.isAbsolute()) continue;
                Path command = executableOutsideProject(entry.resolve(program), projectRoot);
                if (command != null) return command;
            } catch (java.nio.file.InvalidPathException invalidEntry)
            {
                // Ignore malformed PATH entries.
            }
        }
        return null;
    }

    private static Path executableOutsideProject(Path candidate, Path projectRoot)
    {
        if (!Files.isRegularFile(candidate) || !Files.isExecutable(candidate)) return null;
        try
        {
            Path real = candidate.toRealPath();
            return real.startsWith(projectRoot) ? null : real;
        } catch (IOException inaccessible)
        {
            return null;
        }
    }

    private void runBatch(Path command, Request request, Page page, List<Path> batch, long deadline, ExecutorService reader)
            throws IOException
    {
        if (batch.isEmpty()) return;
        List<String> arguments = new ArrayList<>(List.of(command.toString(), "--no-config", "--json", "--threads=1",
                "--crlf", "--maxdepth", "0",
                "--max-filesize", Integer.toString(CodeFiles.MAX_BYTES), "--max-count",
                Integer.toString(request.headLimit() + 1)));
        if (!request.regex()) arguments.add("--fixed-strings");
        if (!request.caseSensitive()) arguments.add("--ignore-case");
        arguments.addAll(List.of("-e", request.pattern(), "--"));
        for (Path file : batch)
        {
            if (!request.guard().resolveSafe(file.toString()).equals(file)
                    || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException("搜索路径已变化");
            arguments.add(file.toString());
        }
        Process process = new ProcessBuilder(arguments).directory(command.getParent().toFile())
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        Set<Path> allowed = new HashSet<>(batch);
        Future<?> task = reader.submit(() ->
        {
            readMatches(request, page, process, allowed);
            return null;
        });
        try (var cancellation = CancellationContext.onCancel(process::destroyForcibly))
        {
            while (true)
            {
                CancellationContext.throwIfCancelled();
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) throw new IOException("rg 搜索超时");
                try
                {
                    task.get(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(100)), TimeUnit.NANOSECONDS);
                    return;
                } catch (TimeoutException waiting)
                {
                    // Obtain cancellation and the shared deadline on the next iteration.
                }
            }
        } catch (InterruptedException interrupted)
        {
            Thread.currentThread().interrupt();
            CancellationContext.throwIfCancelled();
        } catch (ExecutionException failed)
        {
            throw new IOException("rg 搜索失败", failed.getCause());
        } finally
        {
            if (process.isAlive()) process.destroyForcibly();
            task.cancel(true);
        }
    }

    private void readMatches(Request request, Page page, Process process, Set<Path> allowed)
            throws IOException, InterruptedException
    {
        Path previous = null;
        List<String> lines = List.of();
        try (var stdout = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8)))
        {
            String json;
            while ((json = stdout.readLine()) != null)
            {
                var event = Json.parse(json);
                if (!event.path("type").asText().equals("match")) continue;
                var data = event.path("data");
                var pathText = data.path("path").path("text");
                if (!pathText.isTextual()) throw new IOException("rg 返回无法解码的路径");
                Path file = request.guard().root().resolve(pathText.textValue()).normalize();
                if (!allowed.contains(file)) throw new IOException("rg 返回搜索范围外的路径");
                if (!file.equals(previous))
                {
                    lines = CodeFiles.readText(request.guard(), file)
                            .map(text -> text.content().lines().toList()).orElseGet(List::of);
                    previous = file;
                }
                int number = data.path("line_number").asInt();
                if (lines.isEmpty()) continue;
                String matched = data.path("lines").path("text").asText().replaceFirst("\\r?\\n$", "");
                if (number < 1 || number > lines.size() || !matched.equals(lines.get(number - 1)))
                {
                    throw new IOException("rg 与当前文件内容的行号不一致");
                }
                if (!page.offer(CodeFiles.relative(request.guard(), file), lines, number)) return;
            }
        }
        int exit = process.waitFor();
        if (exit != 0 && exit != 1) throw new IOException("rg 退出码 " + exit);
    }
}
