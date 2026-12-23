package cn.edu.sit.agent.llm;

import cn.edu.sit.agent.config.AgentConfig.ChatSettings;

import java.util.Map;

public final class StepClient extends AbstractOpenAiCompatibleClient {
    StepClient(ChatSettings settings, ModelProfile profile) { super(settings, profile); }

    @Override public String getProviderName() { return ModelProvider.STEP.id(); }

    @Override protected boolean sendsReasoningHistory() { return getModelName().startsWith("step-5"); }

    @Override protected void customizeRequestBody(Map<String, Object> body) {
        body.remove("stream_options");
        body.put("reasoning_format", "deepseek-style");
    }
}
