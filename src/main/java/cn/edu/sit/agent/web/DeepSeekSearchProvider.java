package cn.edu.sit.agent.web;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;

final class DeepSeekSearchProvider extends RemoteSearchProvider
{
    DeepSeekSearchProvider(String key, WebTransport transport)
    {
        super(key, "https://api.deepseek.com/v1/tools/search", "DEEPSEEK_SEARCH_API_KEY", transport);
    }

    @Override
    public String name()
    {
        return "deepseek";
    }

    @Override
    protected Map<String, Object> payload(String query, int limit)
    {
        return Map.of("query", query, "count", limit, "need_content", false);
    }

    @Override
    protected JsonNode items(JsonNode root)
    {
        return root.path("results");
    }

    @Override
    protected Hit fields(JsonNode item)
    {
        String snippet = item.path("snippet").asText("");
        return new Hit(item.path("title").asText(""), item.path("url").asText(""),
                snippet.isBlank() ? item.path("summary").asText("") : snippet, item.path("site_name").asText(""));
    }
}
