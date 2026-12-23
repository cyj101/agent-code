package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.config.AgentConfig;
import cn.edu.sit.agent.util.Json;
import cn.edu.sit.agent.web.NetworkPolicy;
import cn.edu.sit.agent.web.PageFetcher;
import cn.edu.sit.agent.web.SearchProvider;
import cn.edu.sit.agent.web.SearchProviderFactory;
import cn.edu.sit.agent.web.WebException;
import cn.edu.sit.agent.web.WebFetcher;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;

final class WebTools
{
    private WebTools()
    {
    }

    static void register(ToolRegistry registry, AgentConfig config)
    {
        var settings = config.web();
        var policy = new NetworkPolicy(settings.allowHosts(), settings.denyHosts());
        registry.register(new WebSearchTool(SearchProviderFactory.create(config, policy)));
        registry.register(new WebFetchTool(new WebFetcher(policy)));
    }

    private record WebSearchTool(SearchProvider provider) implements Tool
    {
        @Override
        public String name()
        {
            return "web_search";
        }

        @Override
        public boolean mayChangeState()
        {
            return false;
        }

        @Override
        public String description()
        {
            return "搜索公开网页，返回排名、标题、URL、摘要和来源。查询只包含必要的公开关键词。";
        }

        @Override
        public JsonNode parameters()
        {
            return Json.parseUnchecked("""
                    {"type":"object","properties":{"query":{"type":"string","minLength":1,"maxLength":70},
                    "top_k":{"type":"integer","minimum":1,"maximum":8}},
                    "required":["query"],"additionalProperties":false}
                    """);
        }

        @Override
        public String execute(Map<String, Object> args) throws Exception
        {
            String query = ((String) args.get("query")).strip();
            if (query.isBlank())
                throw new ToolException(ToolExecutionResult.Error.INVALID_ARGUMENT, "搜索查询不能为空。");
            int limit = ((Number) args.getOrDefault("top_k", 3)).intValue();
            try
            {
                var results = provider.search(query, limit);
                return Json.write(Map.of("provider", provider.name(), "offline", "stub".equals(provider.name()),
                        "query", query, "results", results));
            } catch (WebException e)
            {
                throw asToolError(e);
            }
        }
    }

    private record WebFetchTool(PageFetcher fetcher) implements Tool
    {
        @Override
        public String name()
        {
            return "web_fetch";
        }

        @Override
        public boolean mayChangeState()
        {
            return false;
        }

        @Override
        public String description()
        {
            return "读取指定公网 HTTP 或 HTTPS 网页的正文，返回最终 URL、标题、正文和截断标记。";
        }

        @Override
        public JsonNode parameters()
        {
            return Json.parseUnchecked("""
                    {"type":"object","properties":{"url":{"type":"string","minLength":1,"maxLength":4096},
                    "max_chars":{"type":"integer","minimum":1,"maximum":12000}},
                    "required":["url"],"additionalProperties":false}
                    """);
        }

        @Override
        public String execute(Map<String, Object> args) throws Exception
        {
            int max = ((Number) args.getOrDefault("max_chars", WebFetcher.MAX_TEXT_CHARS)).intValue();
            try
            {
                return Json.write(fetcher.fetchPage((String) args.get("url"), max));
            } catch (WebException e)
            {
                throw asToolError(e);
            }
        }
    }

    private static ToolException asToolError(WebException failure)
    {
        var error = switch (failure.reason())
        {
            case INVALID_INPUT -> ToolExecutionResult.Error.INVALID_ARGUMENT;
            case DENIED -> ToolExecutionResult.Error.PERMISSION;
            case TIMEOUT -> ToolExecutionResult.Error.TIMEOUT;
            case RATE_LIMIT, TOO_LARGE, UPSTREAM -> ToolExecutionResult.Error.EXECUTION_ERROR;
        };
        return new ToolException(error, failure.getMessage());
    }
}
