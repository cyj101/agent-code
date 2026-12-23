package cn.edu.sit.agent.web;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;

final class ZhipuSearchProvider extends RemoteSearchProvider
{
    ZhipuSearchProvider(String key, WebTransport transport)
    {
        super(key, "https://open.bigmodel.cn/api/paas/v4/web_search", "ZHIPU_SEARCH_API_KEY", transport);
    }

    @Override
    public String name()
    {
        return "zhipu";
    }

    @Override
    protected Map<String, Object> payload(String query, int limit)
    {
        return Map.of("search_query", query, "search_engine", "search_std", "search_intent", false, "count", limit);
    }

    @Override
    protected JsonNode items(JsonNode root)
    {
        return root.path("search_result");
    }

    @Override
    protected Hit fields(JsonNode item)
    {
        return new Hit(item.path("title").asText(""), item.path("link").asText(""),
                item.path("content").asText(""), item.path("media").asText(""));
    }
}
