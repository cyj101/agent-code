package cn.edu.sit.agent.web;

import cn.edu.sit.agent.config.AgentConfig;
import cn.edu.sit.agent.config.ConfigException;
import cn.edu.sit.agent.llm.ModelProvider;
import okhttp3.HttpUrl;

import java.util.Locale;

public final class SearchProviderFactory
{
    private SearchProviderFactory()
    {
    }

    public static SearchProvider create(AgentConfig config, NetworkPolicy policy)
    {
        return create(config, new WebTransport(policy));
    }

    static SearchProvider create(AgentConfig config, WebTransport transport)
    {
        var web = config.web();
        return switch (web.searchProvider().toLowerCase(Locale.ROOT))
        {
            case "stub" -> new StubSearchProvider();
            case "deepseek" ->
                    new DeepSeekSearchProvider(key(web.deepSeekSearchKey(), config, ModelProvider.DEEPSEEK), transport);
            case "zhipu" -> new ZhipuSearchProvider(key(web.zhipuSearchKey(), config, ModelProvider.GLM), transport);
            default -> throw new ConfigException("SEARCH_PROVIDER 可选 stub、deepseek 或 zhipu。");
        };
    }

    private static String key(String dedicated, AgentConfig config, ModelProvider provider)
    {
        if (dedicated != null) return dedicated;
        var settings = config.chat(provider);
        HttpUrl configured = HttpUrl.parse(settings.baseUrl());
        HttpUrl official = HttpUrl.get(provider.baseUrl());
        // Credentials configured for a gateway are scoped to that gateway, even if its model is DeepSeek or GLM.
        if (configured == null || !configured.isHttps() || configured.port() != official.port()
                || !configured.host().equals(official.host()) || configured.uri().getRawUserInfo() != null) return null;
        return settings.apiKey();
    }
}
