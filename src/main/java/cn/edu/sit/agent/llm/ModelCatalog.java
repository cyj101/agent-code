package cn.edu.sit.agent.llm;

import cn.edu.sit.agent.config.AgentConfig;
import cn.edu.sit.agent.config.ConfigException;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static cn.edu.sit.agent.llm.ModelProfile.AUTOMATIC_CACHE;
import static cn.edu.sit.agent.llm.ModelProfile.NO_CACHE;
import static cn.edu.sit.agent.llm.ModelProvider.*;

public final class ModelCatalog {
    private static final Pattern MODEL_ID = Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N}._:/@+-]{0,199}");
    private static final Map<ModelProvider, Map<String, ModelProfile>> BUILT_INS = Map.of(
            DEEPSEEK, Map.of("deepseek-flash", new ModelProfile(1_000_000, AUTOMATIC_CACHE, false, true),
                    "deepseek-v4-pro", new ModelProfile(1_000_000, AUTOMATIC_CACHE, false, true)),
            GLM, Map.of("glm-5.3-flash", new ModelProfile(1_000_000, AUTOMATIC_CACHE, true, true)),
            KIMI, Map.of("kimi-k3.1-pro", new ModelProfile(1_000_000, AUTOMATIC_CACHE, true, true)),
            STEP, Map.of("step-3.5-flash", new ModelProfile(256_000, AUTOMATIC_CACHE, false, null)),
            HUNYUAN, Map.of("hy4", new ModelProfile(1_024_000, AUTOMATIC_CACHE, true, true)),
            MOCK, Map.of("mock-default", new ModelProfile(128_000, NO_CACHE, false, false)));

    private ModelCatalog() { }

    public record Selection(String provider, String model) {
        public Selection {
            ModelProvider parsed = ModelProvider.parse(provider);
            provider = parsed.id();
            requireModelId(model);
            if (parsed == MOCK && !MOCK.defaultModel().equals(model))
                throw new ConfigException("用法：/model mock，离线供应商使用 mock-default。");
        }
    }

    public record Entry(Selection selection, ModelProfile profile) { }

    public static boolean validModelId(String model) {
        return model != null && MODEL_ID.matcher(model).matches();
    }

    public static void requireModelId(String model) {
        if (!validModelId(model)) throw new ConfigException("模型 ID 格式无效。");
    }

    public static ModelProfile profile(ModelProvider provider, String model, Map<String, ModelProfile> saved) {
        ModelProfile standard = BUILT_INS.get(provider).getOrDefault(model, ModelProfile.UNKNOWN);
        ModelProfile override = saved.get(model);
        return override == null ? standard : override.over(standard);
    }

    public static List<Entry> list(AgentConfig config, Map<String, Map<String, ModelProfile>> saved) {
        var result = new ArrayList<Entry>();
        for (ModelProvider provider : ModelProvider.values()) {
            Map<String, ModelProfile> custom = saved.getOrDefault(provider.id(), Map.of());
            var models = new LinkedHashSet<String>();
            models.add(provider.defaultModel());
            BUILT_INS.get(provider).keySet().stream().sorted().forEach(models::add);
            String configured = config.chat(provider).model();
            if (validModelId(configured)) models.add(configured);
            custom.keySet().stream().sorted().forEach(models::add);
            for (String id : models) result.add(new Entry(new Selection(provider.id(), id), profile(provider, id, custom)));
        }
        return List.copyOf(result);
    }

    public static boolean contains(ModelProvider provider, String model, AgentConfig config, Map<String, ModelProfile> saved) {
        return isBuiltIn(provider, model) || config.chat(provider).model().equals(model) || saved.containsKey(model);
    }

    public static boolean isBuiltIn(ModelProvider provider, String model) { return BUILT_INS.get(provider).containsKey(model); }
}
