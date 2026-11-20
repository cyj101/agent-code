package cn.edu.sit.agent.llm;

import cn.edu.sit.agent.config.AgentConfig;
import cn.edu.sit.agent.config.ConfigException;

import java.util.Locale;
import java.util.Objects;

public final class LlmClientFactory {
    private LlmClientFactory() {
    }

    public static LlmClient createFromConfig(AgentConfig config) {
        Objects.requireNonNull(config, "config");
        return create(config.hasApiKey() ? config.getProvider() : "mock", config);
    }

    public static LlmClient create(String provider, AgentConfig config) {
        Objects.requireNonNull(config, "config");
        if (provider == null) {
            throw new ConfigException("请指定 mock 或 deepseek");
        }
        return switch (provider.strip().toLowerCase(Locale.ROOT)) {
            case "mock" -> new MockClient();
            case "deepseek" -> {
                if (!config.hasApiKey()) {
                    throw new ConfigException("未配置 API Key，请在本地 .env 中填写 DEEPSEEK_API_KEY 或 LLM_API_KEY");
                }
                yield new DeepSeekClient(config);
            }
            default -> throw new ConfigException("不支持该 provider，可选 mock 或 deepseek");
        };
    }
}
