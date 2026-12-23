package cn.edu.sit.agent.llm;

import cn.edu.sit.agent.config.AgentConfig.ChatSettings;

import java.util.Map;

public final class GLMClient extends AbstractOpenAiCompatibleClient {
    GLMClient(ChatSettings settings, ModelProfile profile) { super(settings, profile); }

    @Override public String getProviderName() { return ModelProvider.GLM.id(); }

    @Override protected boolean sendsReasoningHistory() { return getModelName().startsWith("glm-5"); }

    @Override protected void customizeRequestBody(Map<String, Object> body) {
        if (getModelName().startsWith("glm-5.3")) {
            body.put("thinking", Map.of("type", "enabled", "clear_thinking", false));
        }
    }
}
