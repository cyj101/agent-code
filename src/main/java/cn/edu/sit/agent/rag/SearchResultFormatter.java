package cn.edu.sit.agent.rag;

import cn.edu.sit.agent.util.Json;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class SearchResultFormatter
{
    private static final int TOOL_PREVIEW_CHARS = 400;
    private static final String NO_INDEX = "当前项目还没有可用的代码索引。可运行 /index，或用 glob_files / grep_code 实时查找。";

    private SearchResultFormatter()
    {
    }

    public static String formatForCli(CodeRetriever.Outcome outcome)
    {
        if (!outcome.indexed()) return NO_INDEX;
        StringBuilder output = new StringBuilder();
        if (outcome.keywordOnly()) output.append("查询向量不可用，以下为关键词结果。\n");
        if (outcome.hits().isEmpty()) return output.append("未找到相关代码块。").toString();
        for (var hit : outcome.hits())
        {
            CodeChunk chunk = hit.chunk();
            output.append(String.format(Locale.ROOT, "  [%s:%s] %s:%d-%d  综合得分 %.2f%n",
                    chunk.chunkType(), chunk.name(), chunk.filePath(), chunk.startLine(), chunk.endLine(), hit.score()));
        }
        return output.toString().stripTrailing();
    }

    public static String formatForTool(CodeRetriever.Outcome outcome) throws IOException
    {
        if (!outcome.indexed())
        {
            return Json.write(Map.of("indexed", false, "message", NO_INDEX, "results", List.of()));
        }
        var results = outcome.hits().stream().map(hit ->
        {
            CodeChunk chunk = hit.chunk();
            return Map.of("path", chunk.filePath(), "type", chunk.chunkType(), "name", chunk.name(),
                    "start_line", chunk.startLine(), "end_line", chunk.endLine(), "score", hit.score(),
                    "preview", preview(chunk.content()));
        }).toList();
        return Json.write(Map.of("indexed", true, "keyword_only", outcome.keywordOnly(), "results", results));
    }

    private static String preview(String text)
    {
        if (text.length() <= TOOL_PREVIEW_CHARS) return text;
        int end = TOOL_PREVIEW_CHARS;
        if (Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return text.substring(0, end) + "…";
    }
}
