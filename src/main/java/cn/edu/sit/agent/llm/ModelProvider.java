package cn.edu.sit.agent.llm;

import cn.edu.sit.agent.config.ConfigException;

import java.util.Locale;

public enum ModelProvider {
    DEEPSEEK("https://api.deepseek.com", "deepseek-flash"),
    GLM("https://open.bigmodel.cn/api/paas/v4", "glm-5.3-flash"),
    KIMI("https://api.moonshot.cn/v1", "kimi-k3.1-pro"),
    STEP("https://api.stepfun.com/v1", "step-3.5-flash"),
    HUNYUAN("https://tokenhub.tencentmaas.com/v1", "hy4"),
    MOCK(null, "mock-default");

    private final String baseUrl;
    private final String defaultModel;

    ModelProvider(String baseUrl, String defaultModel) {
        this.baseUrl = baseUrl;
        this.defaultModel = defaultModel;
    }

    public String id() { return name().toLowerCase(Locale.ROOT); }
    public String baseUrl() { return baseUrl; }
    public String defaultModel() { return defaultModel; }

    public static ModelProvider parse(String name) {
        if (name != null) {
            for (var provider : values()) {
                if (provider.id().equalsIgnoreCase(name.strip())) return provider;
            }
        }
        throw new ConfigException("不支持该 provider，可选 deepseek、glm、kimi、step、hunyuan 或 mock。");
    }
}
