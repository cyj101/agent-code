package cn.edu.sit.agent.cli;

import cn.edu.sit.agent.config.AgentConfig;
import cn.edu.sit.agent.config.ConfigException;
import cn.edu.sit.agent.config.ModelConfigStore;
import cn.edu.sit.agent.config.ModelConfigStore.State;
import cn.edu.sit.agent.llm.LlmClient;
import cn.edu.sit.agent.llm.LlmClientFactory;
import cn.edu.sit.agent.llm.ModelCatalog;
import cn.edu.sit.agent.llm.ModelCatalog.Selection;
import cn.edu.sit.agent.llm.ModelDiscovery;
import cn.edu.sit.agent.llm.ModelProvider;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Function;
import java.util.function.UnaryOperator;

final class ModelCommands {
    private static final String USAGE = "用法：/model、/model list、/model <provider> [model]、/model add <provider> <model> 或 /model refresh <provider>";
    private final AgentConfig config;
    private final PrintWriter output;
    private final ModelConfigStore store;
    private final Function<String, LlmClient> clientOverride;
    private final ModelDiscovery discovery = new ModelDiscovery();
    private State state = State.EMPTY;

    ModelCommands(AgentConfig config, PrintWriter output, Path dataRoot, Function<String, LlmClient> clientOverride) {
        this.config = config;
        this.output = output;
        this.clientOverride = clientOverride;
        store = dataRoot == null ? null : new ModelConfigStore(dataRoot);
        if (store != null) {
            try {
                state = store.read();
            } catch (IOException | SecurityException unavailable) {
                output.println("无法读取模型配置，使用内置目录。原配置文件已保留。");
            }
        }
    }

    LlmClient startupClient() {
        return create(LlmClientFactory.startupSelection(config, state, output::println));
    }

    record Switch(Selection selection, LlmClient client) { }

    Switch execute(String[] parts, LlmClient active) {
        if (parts.length == 1) {
            output.printf("当前 provider=%s, model=%s%n", active.getProviderName(), active.getModelName());
            return null;
        }
        try {
            return switch (parts[1]) {
                case "list" -> {
                    if (parts.length == 2) list(active);
                    else output.println(USAGE);
                    yield null;
                }
                case "add" -> {
                    if (parts.length == 4) register(ModelProvider.parse(parts[2]), List.of(parts[3]), false);
                    else output.println(USAGE);
                    yield null;
                }
                case "refresh" -> {
                    if (parts.length == 3) {
                        ModelProvider provider = ModelProvider.parse(parts[2]);
                        register(provider, discovery.discover(provider, config), true);
                    } else output.println(USAGE);
                    yield null;
                }
                default -> prepareSwitch(parts);
            };
        } catch (ConfigException | IOException failure) {
            output.println(failure.getMessage());
            return null;
        }
    }

    boolean saveSwitch(Switch requested) {
        try {
            update(before -> before.select(requested.selection()));
            return true;
        } catch (IOException failure) {
            output.println(failure.getMessage());
            return false;
        }
    }

    private Switch prepareSwitch(String[] parts) {
        if (parts.length > 3) {
            output.println(USAGE);
            return null;
        }
        Selection selection;
        if (parts.length == 2) {
            selection = resolve(parts[1]);
        } else {
            ModelProvider provider = ModelProvider.parse(parts[1]);
            selection = new Selection(provider.id(), parts[2]);
            if (!ModelCatalog.contains(provider, selection.model(), config, state.profiles(provider)))
                throw new ConfigException("模型尚未登记，请用 /model add <provider> <model>。");
        }
        return new Switch(selection, create(selection));
    }

    private Selection resolve(String name) {
        for (var provider : ModelProvider.values()) {
            if (provider.id().equalsIgnoreCase(name)) return LlmClientFactory.defaultSelection(provider, config);
        }
        List<Selection> matches = ModelCatalog.list(config, state.models()).stream().map(ModelCatalog.Entry::selection)
                .filter(entry -> entry.model().equals(name)).toList();
        if (matches.size() == 1) return matches.get(0);
        if (matches.isEmpty()) throw new ConfigException("找不到该供应商或模型，请用 /model list 查看目录。");
        throw new ConfigException("多个供应商使用此模型 ID，请用 /model <provider> <model> 选择。");
    }

    private LlmClient create(Selection selection) {
        return clientOverride == null ? LlmClientFactory.create(selection, config, state) : clientOverride.apply(selection.provider());
    }

    private void list(LlmClient active) {
        for (var entry : ModelCatalog.list(config, state.models())) {
            var candidate = entry.selection();
            boolean selected = candidate.provider().equals(active.getProviderName()) && candidate.model().equals(active.getModelName());
            output.printf("%s %-9s %-25s %s%n", selected ? "*" : " ", candidate.provider(), candidate.model(),
                    formatWindow(entry.profile().contextWindow()));
        }
    }

    private static String formatWindow(Integer tokens) {
        if (tokens == null) return "窗口未知";
        if (tokens % 1_000_000 == 0) return tokens / 1_000_000 + "M";
        if (tokens % 1000 == 0) return tokens / 1000 + "K";
        return tokens.toString();
    }

    private void register(ModelProvider provider, List<String> ids, boolean refresh) throws IOException {
        var result = update(before -> before.register(provider, ids));
        int added = result.after().profiles(provider).size() - result.before().profiles(provider).size();
        output.println(refresh ? "已刷新 " + provider.id() + "，新增 " + added + " 个模型。"
                : added == 0 ? "模型已在目录中。" : "已登记 " + provider.id() + " / " + ids.get(0) + "。");
    }

    private ModelConfigStore.Update update(UnaryOperator<State> mutation) throws IOException {
        try {
            var result = store == null ? new ModelConfigStore.Update(state, mutation.apply(state)) : store.update(mutation);
            state = result.after();
            return result;
        } catch (IOException | SecurityException failure) {
            throw new IOException("模型配置保存失败，保留原配置和当前模型。");
        }
    }
}
