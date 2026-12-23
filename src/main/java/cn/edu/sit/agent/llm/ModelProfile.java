package cn.edu.sit.agent.llm;

import cn.edu.sit.agent.config.ConfigException;

/** Null fields represent capabilities that the directory has not verified. */
public record ModelProfile(Integer contextWindow, String cacheMode, Boolean imageInput, Boolean reasoningHistory) {
    public static final String NO_CACHE = "none";
    public static final String AUTOMATIC_CACHE = "automatic-prefix-cache";
    public static final ModelProfile UNKNOWN = new ModelProfile(null, null, null, null);

    public ModelProfile {
        if (contextWindow != null && (contextWindow < 128 || contextWindow > 10_000_000))
            throw new ConfigException("模型上下文窗口超出范围。");
        if (cacheMode != null && !NO_CACHE.equals(cacheMode) && !AUTOMATIC_CACHE.equals(cacheMode))
            throw new ConfigException("模型缓存模式无效。");
    }

    ModelProfile over(ModelProfile baseline) {
        return new ModelProfile(contextWindow == null ? baseline.contextWindow : contextWindow,
                cacheMode == null ? baseline.cacheMode : cacheMode,
                imageInput == null ? baseline.imageInput : imageInput,
                reasoningHistory == null ? baseline.reasoningHistory : reasoningHistory);
    }
}
