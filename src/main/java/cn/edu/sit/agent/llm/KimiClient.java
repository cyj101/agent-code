package cn.edu.sit.agent.llm;

import cn.edu.sit.agent.config.AgentConfig.ChatSettings;

import java.util.Map;

public final class KimiClient extends AbstractOpenAiCompatibleClient {
    KimiClient(ChatSettings settings, ModelProfile profile) { super(settings, profile); }

    @Override public String getProviderName() { return ModelProvider.KIMI.id(); }

    @Override protected boolean sendsReasoningHistory() { return getModelName().startsWith("kimi-k"); }

    @Override protected void customizeRequestBody(Map<String, Object> body) {
        // Let the selected Kimi model pick its supported sampling defaults.
        body.remove("temperature");
    }
}
