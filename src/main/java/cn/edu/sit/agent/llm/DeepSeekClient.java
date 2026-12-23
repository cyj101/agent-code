package cn.edu.sit.agent.llm;

import cn.edu.sit.agent.config.AgentConfig;
import cn.edu.sit.agent.config.AgentConfig.ChatSettings;
import okhttp3.OkHttpClient;

import java.util.Map;

/** DeepSeek uses the common transport with non-thinking mode for phase-01 demos. */
public final class DeepSeekClient extends AbstractOpenAiCompatibleClient {
    public DeepSeekClient(AgentConfig config) {
        this(config.chat(ModelProvider.DEEPSEEK), ModelCatalog.profile(ModelProvider.DEEPSEEK,
                config.chat(ModelProvider.DEEPSEEK).model(), Map.of()));
    }

    DeepSeekClient(AgentConfig config, OkHttpClient httpClient, LlmRetryPolicy retryPolicy) {
        super(config.chat(ModelProvider.DEEPSEEK), ModelCatalog.profile(ModelProvider.DEEPSEEK,
                config.chat(ModelProvider.DEEPSEEK).model(), Map.of()), httpClient, retryPolicy);
    }

    DeepSeekClient(ChatSettings settings, ModelProfile profile) { super(settings, profile); }

    @Override
    public String getProviderName() {
        return "deepseek";
    }

    @Override protected boolean sendsReasoningHistory() { return true; }

    @Override
    protected void customizeRequestBody(Map<String, Object> body) {
        body.put("thinking", Map.of("type", "disabled"));
    }
}
