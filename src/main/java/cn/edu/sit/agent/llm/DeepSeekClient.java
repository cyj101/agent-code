package cn.edu.sit.agent.llm;

import cn.edu.sit.agent.config.AgentConfig;
import okhttp3.OkHttpClient;

import java.util.Map;

/** DeepSeek uses the common transport with non-thinking mode for phase-01 demos. */
public final class DeepSeekClient extends AbstractOpenAiCompatibleClient {
    public DeepSeekClient(AgentConfig config) {
        super(config);
    }

    DeepSeekClient(AgentConfig config, OkHttpClient httpClient, LlmRetryPolicy retryPolicy) {
        super(config, httpClient, retryPolicy);
    }

    @Override
    public String getProviderName() {
        return "deepseek";
    }

    @Override
    protected void customizeRequestBody(Map<String, Object> body) {
        body.put("thinking", Map.of("type", "disabled"));
    }
}
