package cn.edu.sit.agent.llm;

import cn.edu.sit.agent.config.AgentConfig;
import cn.edu.sit.agent.config.ModelConfigStore;
import cn.edu.sit.agent.config.ModelConfigStore.State;
import cn.edu.sit.agent.llm.ModelCatalog.Selection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ModelCatalogTest {
    @TempDir Path directory;

    @Test void mergesBuiltInConfiguredAndDiscoveredModelsWithoutInventingCapabilities() {
        var config = AgentConfig.load(directory, Map.of("GLM_MODEL", "my-glm"));
        var state = State.EMPTY.register(ModelProvider.GLM, List.of("glm-5.3-flash", "model-produced-by-server",
                "model-produced-by-server"));
        var entries = ModelCatalog.list(config, state.models());
        assertEquals(List.of("glm-5.3-flash", "my-glm", "model-produced-by-server"), entries.stream()
                .filter(entry -> entry.selection().provider().equals("glm")).map(entry -> entry.selection().model()).toList());
        assertTrue(entries.stream().anyMatch(entry -> entry.selection().model().equals("glm-5.3-flash")
                && entry.profile().contextWindow() == 1_000_000 && entry.profile().imageInput()));
        assertEquals(ModelProfile.UNKNOWN, state.profiles(ModelProvider.GLM).get("model-produced-by-server"));
        assertFalse(ModelCatalog.validModelId("unsafe\ntext"));
    }

    @Test void roundTripsSelectionAndProfilesAndPreservesManualOverridesOnRefresh() throws Exception {
        var store = new ModelConfigStore(directory);
        var manual = new ModelProfile(64_000, "none", false, false);
        var choice = new Selection("glm", "user-model");
        State actual = store.update(before -> new State(choice, Map.of("glm", Map.of("user-model", manual)))).after();
        assertEquals(actual, new ModelConfigStore(directory).read());

        State merged = store.update(before -> before.register(ModelProvider.GLM, List.of("user-model", "added-by-refresh"))).after();
        assertEquals(manual, merged.profiles(ModelProvider.GLM).get("user-model"));
        assertEquals(choice, merged.selected());
        var config = AgentConfig.load(directory, Map.of("GLM_API_KEY", "never-serialize-this-key"));
        LlmClient client = LlmClientFactory.create(choice, config, merged);
        assertEquals(64_000, client.maxContextWindow());
        assertFalse(client.supportsPromptCaching());
        assertFalse(Files.readString(directory.resolve("config.json")).contains("never-serialize-this-key"));
    }

    @Test void corruptConfigurationIsNeverReplacedByAnUpdate() throws Exception {
        Path file = directory.resolve("config.json");
        Files.writeString(file, "{not-valid-json");
        var store = new ModelConfigStore(directory);
        assertThrows(IOException.class, store::read);
        assertThrows(IOException.class, () -> store.update(before -> before.select(new Selection("mock", "mock-default"))));
        assertEquals("{not-valid-json", Files.readString(file));
    }

    @Test void simultaneousStoresPreserveChangesFromBothCalls() throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        try {
            var a = pool.submit(() -> new ModelConfigStore(directory).update(state -> state.register(ModelProvider.GLM, List.of("glm-custom"))));
            var b = pool.submit(() -> new ModelConfigStore(directory).update(state -> state.register(ModelProvider.KIMI, List.of("kimi-custom"))));
            a.get(5, TimeUnit.SECONDS);
            b.get(5, TimeUnit.SECONDS);
            State loaded = new ModelConfigStore(directory).read();
            assertTrue(loaded.profiles(ModelProvider.GLM).containsKey("glm-custom"));
            assertTrue(loaded.profiles(ModelProvider.KIMI).containsKey("kimi-custom"));
        } finally {
            pool.shutdownNow();
        }
    }
}
