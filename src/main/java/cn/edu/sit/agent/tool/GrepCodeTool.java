package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.policy.PathGuard;
import cn.edu.sit.agent.util.CodeFiles;
import cn.edu.sit.agent.util.Json;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.util.*;

final class GrepCodeTool implements Tool
{
    private final PathGuard guard;
    private final CodeSearchEngine engine;

    GrepCodeTool(PathGuard guard)
    {
        this(guard, new RipgrepCodeSearchEngine());
    }

    GrepCodeTool(PathGuard guard, CodeSearchEngine engine)
    {
        this.guard = guard;
        this.engine = engine;
    }

    private static int number(Map<String, Object> args, String key, int defaultValue)
    {
        return ((Number) args.getOrDefault(key, defaultValue)).intValue();
    }

    private static String format(CodeSearchEngine.Result result, int maxChars) throws IOException
    {
        var reasons = new LinkedHashSet<>(result.partialReasons());
        var matches = new ArrayList<CodeSearchEngine.Match>();
        var reads = new ArrayList<ReadSuggestion>();
        String rendered = render(result.engine(), matches, reads, reasons);
        for (var match : result.matches())
        {
            matches.add(match);
            ReadSuggestion read = null;
            if (reads.size() < 3 && reads.stream().noneMatch(existing -> existing.path().equals(match.path())))
            {
                read = new ReadSuggestion(match.path(), Math.max(1, match.line() - 20), 80);
                reads.add(read);
            }
            String candidate = render(result.engine(), matches, reads, reasons);
            if (candidate.length() <= maxChars)
            {
                rendered = candidate;
                continue;
            }
            reasons.add("max_chars");
            matches.remove(matches.size() - 1);
            if (read != null) reads.remove(reads.size() - 1);
            if (matches.isEmpty())
            {
                matches.add(new CodeSearchEngine.Match(match.path(), match.line(), "", List.of()));
                if (read != null) reads.add(read);
                if (render(result.engine(), matches, reads, reasons).length() > maxChars)
                {
                    reads.clear();
                    if (render(result.engine(), matches, reads, reasons).length() > maxChars) matches.clear();
                }
            }
            rendered = render(result.engine(), matches, reads, reasons);
            while (rendered.length() > maxChars && !matches.isEmpty())
            {
                matches.remove(matches.size() - 1);
                reads.removeIf(suggestion -> matches.stream().noneMatch(hit -> hit.path().equals(suggestion.path())));
                rendered = render(result.engine(), matches, reads, reasons);
            }
            break;
        }
        return rendered;
    }

    private static String render(String engine, List<CodeSearchEngine.Match> matches, List<ReadSuggestion> reads,
                                 Set<String> reasons) throws IOException
    {
        return Json.write(Map.of("engine", engine, "matches", matches, "partial", !reasons.isEmpty(),
                "partial_reasons", reasons, "suggested_reads", reads));
    }

    @Override
    public String name()
    {
        return "grep_code";
    }

    @Override
    public String description()
    {
        return "实时查找字面量或正则，返回项目相对路径、行号和建议的 read_file 参数。";
    }

    @Override
    public JsonNode parameters()
    {
        return Json.parseUnchecked("""
                {"type":"object","properties":{"pattern":{"type":"string","minLength":1,"maxLength":1024},
                "path":{"type":"string"},"glob":{"type":"string","maxLength":512},"regex":{"type":"boolean"},
                "case_sensitive":{"type":"boolean"},"context_lines":{"type":"integer","minimum":0,"maximum":5},
                "max_results":{"type":"integer","minimum":1,"maximum":200},
                "head_limit":{"type":"integer","minimum":1,"maximum":50},
                "max_chars":{"type":"integer","minimum":1000,"maximum":30000}},
                "required":["pattern"],"additionalProperties":false}
                """);
    }

    @Override
    public String execute(Map<String, Object> args) throws Exception
    {
        String pattern = (String) args.get("pattern");
        if (pattern.isBlank() || pattern.indexOf('\0') >= 0 || pattern.indexOf('\r') >= 0 || pattern.indexOf('\n') >= 0)
        {
            throw new ToolException(ToolExecutionResult.Error.INVALID_ARGUMENT, "pattern 必须是非空的单行搜索式");
        }
        try
        {
            var request = new CodeSearchEngine.Request(guard, CodeFiles.start(guard, (String) args.getOrDefault("path", ".")),
                    CodeSearchEngine.glob(guard.root(), (String) args.get("glob")), pattern,
                    (boolean) args.getOrDefault("regex", false), (boolean) args.getOrDefault("case_sensitive", true),
                    number(args, "context_lines", 0), number(args, "max_results", 50), number(args, "head_limit", 20));
            return format(engine.search(request), number(args, "max_chars", 24000));
        } catch (NoSuchFileException missing)
        {
            throw new ToolException(ToolExecutionResult.Error.NOT_FOUND, "搜索起始路径不存在");
        } catch (java.util.regex.PatternSyntaxException invalid)
        {
            throw new ToolException(ToolExecutionResult.Error.INVALID_ARGUMENT, "正则表达式语法无效");
        }
    }

    private record ReadSuggestion(String path, int offset, int limit)
    {
    }
}
