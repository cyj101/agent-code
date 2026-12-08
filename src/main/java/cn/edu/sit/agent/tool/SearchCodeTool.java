package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.rag.CodeRetriever;
import cn.edu.sit.agent.rag.SearchResultFormatter;
import cn.edu.sit.agent.util.Json;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

final class SearchCodeTool implements Tool
{
    private final CodeRetriever retriever;

    SearchCodeTool(CodeRetriever retriever)
    {
        this.retriever = retriever;
    }

    @Override
    public String name()
    {
        return "search_code";
    }

    @Override
    public String description()
    {
        return "用自然语言检索当前项目的已索引代码块。精确匹配可用 glob_files 或 grep_code。";
    }

    @Override
    public JsonNode parameters()
    {
        return Json.parseUnchecked("""
                {"type":"object","properties":{"query":{"type":"string","minLength":1,"maxLength":1000},
                "top_k":{"type":"integer","minimum":1,"maximum":30}},
                "required":["query"],"additionalProperties":false}
                """);
    }

    @Override
    public String execute(Map<String, Object> args) throws Exception
    {
        String query = (String) args.get("query");
        if (query.isBlank()) throw new ToolException(ToolExecutionResult.Error.INVALID_ARGUMENT, "查询不能为空");
        var outcome = retriever == null ? new CodeRetriever.Outcome(false, false, List.of())
                : retriever.search(query, ((Number) args.getOrDefault("top_k", CodeRetriever.DEFAULT_TOP_K)).intValue());
        return SearchResultFormatter.formatForTool(outcome);
    }
}
