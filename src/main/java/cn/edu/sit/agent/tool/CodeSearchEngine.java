package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.policy.PathGuard;
import cn.edu.sit.agent.util.CodeFiles;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

interface CodeSearchEngine
{
    static PathMatcher glob(Path root, String pattern)
    {
        if (pattern == null) return path -> true;
        if (pattern.isBlank()) throw new IllegalArgumentException("glob 不能为空");
        String normalized = pattern.replace('\\', '/');
        var fileSystem = root.getFileSystem();
        PathMatcher matcher = fileSystem.getPathMatcher("glob:" + normalized);
        String simple = normalized.startsWith("**/") ? normalized.substring(3) : normalized;
        PathMatcher nameMatcher = simple.contains("/") ? null : fileSystem.getPathMatcher("glob:" + simple);
        return path -> matcher.matches(path) || nameMatcher != null && nameMatcher.matches(path.getFileName());
    }

    Result search(Request request) throws IOException, InterruptedException;

    record Request(PathGuard guard, Path start, PathMatcher glob, String pattern, boolean regex,
                   boolean caseSensitive, int contextLines, int maxResults, int headLimit)
    {
        boolean includes(Path file, long size)
        {
            return size <= CodeFiles.MAX_BYTES && glob.matches(guard.root().relativize(file));
        }
    }

    record ContextLine(int line, String text)
    {
    }

    record Match(String path, int line, String text, List<ContextLine> context)
    {
    }

    record Result(String engine, List<Match> matches, Set<String> partialReasons)
    {
    }

    final class Page
    {
        private static final int MAX_PREVIEW_CHARS = 2000;
        private final Request request;
        private final List<Match> matches = new ArrayList<>();
        private final Map<String, Integer> counts = new LinkedHashMap<>();
        private final Set<String> reasons = new LinkedHashSet<>();

        Page(Request request)
        {
            this.request = request;
        }

        boolean offer(String path, List<String> lines, int number)
        {
            if (counts.getOrDefault(path, 0) >= request.headLimit())
            {
                partial("head_limit");
                return true;
            }
            if (matches.size() >= request.maxResults())
            {
                partial("max_results");
                return false;
            }
            List<ContextLine> context = new ArrayList<>();
            for (int line = Math.max(1, number - request.contextLines());
                 line <= Math.min(lines.size(), number + request.contextLines()); line++)
            {
                if (line != number) context.add(new ContextLine(line, preview(lines.get(line - 1))));
            }
            matches.add(new Match(path, number, preview(lines.get(number - 1)), context));
            counts.merge(path, 1, Integer::sum);
            return true;
        }

        private String preview(String text)
        {
            if (text.length() <= MAX_PREVIEW_CHARS) return text;
            partial("line_preview");
            int end = MAX_PREVIEW_CHARS;
            if (Character.isHighSurrogate(text.charAt(end - 1))) end--;
            return text.substring(0, end) + "…";
        }

        void partial(String reason)
        {
            reasons.add(reason);
        }

        boolean full()
        {
            return reasons.contains("max_results");
        }

        Result result(String engine)
        {
            return new Result(engine, List.copyOf(matches), java.util.Collections.unmodifiableSet(reasons));
        }
    }
}
