package cn.edu.sit.agent.llm;

import cn.edu.sit.agent.config.AgentConfig;
import cn.edu.sit.agent.config.AgentConfig.ChatSettings;
import cn.edu.sit.agent.config.ConfigException;
import cn.edu.sit.agent.config.ModelConfigStore.State;
import cn.edu.sit.agent.llm.ModelCatalog.Selection;

import java.util.function.Consumer;

public final class LlmClientFactory {
    private LlmClientFactory() { }

    public static LlmClient createFromConfig(AgentConfig config) {
        return create(startupSelection(config, State.EMPTY, notice -> { }), config, State.EMPTY);
    }

    public static LlmClient create(String provider, AgentConfig config) {
        return create(defaultSelection(ModelProvider.parse(provider), config), config, State.EMPTY);
    }

    public static LlmClient create(String provider, String model, AgentConfig config) {
        return create(new Selection(provider, model), config, State.EMPTY);
    }

    public static LlmClient create(Selection selection, AgentConfig config, State state) {
        ModelProvider provider = ModelProvider.parse(selection.provider());
        if (provider == ModelProvider.MOCK) return new MockClient();
        ChatSettings resolved = settings(provider, config);
        var settings = new ChatSettings(resolved.apiKey(), resolved.baseUrl(), selection.model());
        ModelProfile profile = ModelCatalog.profile(provider, selection.model(), state.profiles(provider));
        return switch (provider) {
            case DEEPSEEK -> new DeepSeekClient(settings, profile);
            case GLM -> new GLMClient(settings, profile);
            case KIMI -> new KimiClient(settings, profile);
            case STEP -> new StepClient(settings, profile);
            case HUNYUAN -> new HunyuanClient(settings, profile);
            case MOCK -> throw new IllegalStateException("mock 已处理");
        };
    }

    public static Selection defaultSelection(ModelProvider provider, AgentConfig config) {
        return new Selection(provider.id(), config.chat(provider).model());
    }

    public static Selection startupSelection(AgentConfig config, State state, Consumer<String> notice) {
        if (config.hasExplicitChatSelection()) {
            try {
                return available(defaultSelection(ModelProvider.parse(config.getProvider()), config), config);
            } catch (ConfigException unavailable) {
                notice.accept("启动配置中的模型不可用。" + unavailable.getMessage());
            }
        }
        if (state.selected() != null) {
            try {
                return available(state.selected(), config);
            } catch (ConfigException unavailable) {
                notice.accept("上次选择的模型不可用。" + unavailable.getMessage());
            }
        }
        if (config.chat(ModelProvider.DEEPSEEK).apiKey() != null) {
            try {
                return available(defaultSelection(ModelProvider.DEEPSEEK, config), config);
            } catch (ConfigException unavailable) {
                notice.accept("默认 DeepSeek 模型不可用。" + unavailable.getMessage());
            }
        }
        return defaultSelection(ModelProvider.MOCK, config);
    }

    private static Selection available(Selection selection, AgentConfig config) {
        ModelProvider provider = ModelProvider.parse(selection.provider());
        if (provider != ModelProvider.MOCK) settings(provider, config);
        return selection;
    }

    static ChatSettings settings(ModelProvider provider, AgentConfig config) {
        ChatSettings settings = config.chat(provider);
        if (settings.apiKey() == null)
            throw new ConfigException("未配置 API Key，请设置 " + provider.name() + "_API_KEY。");
        if (!settings.validApiKey()) throw new ConfigException("API Key 含有无效字符。");
        config.validateChatBaseUrl(provider);
        return settings;
    }
}
