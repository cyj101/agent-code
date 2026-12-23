package cn.edu.sit.agent.llm;

import cn.edu.sit.agent.config.AgentConfig.ChatSettings;

public final class HunyuanClient extends AbstractOpenAiCompatibleClient {
    HunyuanClient(ChatSettings settings, ModelProfile profile) { super(settings, profile); }

    @Override public String getProviderName() { return ModelProvider.HUNYUAN.id(); }

    @Override protected boolean sendsReasoningHistory() { return getModelName().startsWith("hy4"); }
}
