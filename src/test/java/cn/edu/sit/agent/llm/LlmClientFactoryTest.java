package cn.edu.sit.agent.llm;

import cn.edu.sit.agent.config.AgentConfig;
import cn.edu.sit.agent.config.ConfigException;
import cn.edu.sit.agent.config.ModelConfigStore.State;
import cn.edu.sit.agent.llm.ModelCatalog.Selection;
import cn.edu.sit.agent.util.Json;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class LlmClientFactoryTest {
    @TempDir
    Path directory;

    @Test
    void missingKeyUsesMockAndCannotSelectDeepSeek() {
        AgentConfig config = AgentConfig.load(directory, Map.of());

        assertInstanceOf(MockClient.class, LlmClientFactory.createFromConfig(config));
        assertThrows(ConfigException.class, () -> LlmClientFactory.create("deepseek", config));
    }

    @Test
    void configuredKeyUsesDeepSeekWhileMockRemainsSelectable() {
        AgentConfig config = AgentConfig.load(directory, Map.of("LLM_API_KEY", "test-only-key",
                "LLM_MODEL", "configured-model"));

        LlmClient client = LlmClientFactory.createFromConfig(config);

        assertInstanceOf(DeepSeekClient.class, client);
        assertEquals("deepseek", client.getProviderName());
        assertEquals("configured-model", client.getModelName());
        assertInstanceOf(MockClient.class, LlmClientFactory.create(" MOCK ", config));
    }

    @Test
    void unsupportedProviderFailsWithoutEchoingInput() {
        AgentConfig config = AgentConfig.load(directory, Map.of());

        ConfigException failure = assertThrows(ConfigException.class,
                () -> LlmClientFactory.create("secret-input", config));

        assertFalse(failure.getMessage().contains("secret-input"));
    }

    @ParameterizedTest
    @EnumSource(value = ModelProvider.class, names = "MOCK", mode = EnumSource.Mode.EXCLUDE)
    void providerUsesOwnEndpointKeyAndModelAndKeepsToolHistory(ModelProvider provider) throws Exception {
        try (var server = new MockWebServer()) {
            var config = AgentConfig.load(directory, Map.of(provider.name() + "_API_KEY", "provider-key",
                    provider.name() + "_BASE_URL", server.url("/test/v1/chat/completions/").toString()));
            String customModel = provider.id() + "-test";
            LlmClient client = LlmClientFactory.create(provider.id(), customModel, config);
            Class<? extends LlmClient> type = switch (provider) {
                case DEEPSEEK -> DeepSeekClient.class;
                case GLM -> GLMClient.class;
                case KIMI -> KimiClient.class;
                case STEP -> StepClient.class;
                case HUNYUAN -> HunyuanClient.class;
                case MOCK -> MockClient.class;
            };
            assertInstanceOf(type, client);

            // The built-in model selects provider-specific reasoning and capability defaults.
            LlmClient standard = LlmClientFactory.create(provider.id(), config);
            assertEquals(provider.defaultModel(), standard.getModelName());
            assertTrue(standard.supportsPromptCaching());
            assertTrue(standard.maxContextWindow() >= 128_000);

            var oldCalls = List.of(new ToolCall("old-a", "echo", "{}"), new ToolCall("old-b", "echo", "{}"));
            var messages = List.of(Message.user("task"), Message.assistant(new ChatResponse("", "prior reasoning", oldCalls,
                    "tool_calls", null)), Message.tool("old-a", "a"), Message.tool("old-b", "b"));
            server.enqueue(new MockResponse().setHeader("Content-Type", "text/event-stream")
                    .setBody("""
                            data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":1,"id":"new-b","function":{"name":"echo","arguments":"{"}},{"index":0,"id":"new-a","function":{"name":"echo","arguments":"{}"}}]},"finish_reason":null}]}

                            data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":1,"function":{"arguments":"}"}}]},"finish_reason":"tool_calls"}]}

                            data: [DONE]

                            """));
            ChatResponse response = standard.chatOnce(messages, List.of(), StreamSink.NO_OP);
            assertEquals(List.of("new-a", "new-b"), response.toolCalls().stream().map(ToolCall::id).toList());
            assertEquals("{}", response.toolCalls().get(1).arguments());
            var request = server.takeRequest(3, TimeUnit.SECONDS);
            assertNotNull(request);
            assertEquals("/test/v1/chat/completions", request.getPath());
            assertEquals("Bearer provider-key", request.getHeader("Authorization"));
            var body = Json.parse(request.getBody().readUtf8());
            assertEquals(provider.defaultModel(), body.path("model").asText());
            var assistant = body.path("messages").get(1);
            assertEquals(provider != ModelProvider.STEP, assistant.has("reasoning_content"));
            assertEquals("old-a", assistant.path("tool_calls").get(0).path("id").asText());
            assertEquals("old-b", body.path("messages").get(3).path("tool_call_id").asText());
            if (provider == ModelProvider.GLM) assertFalse(body.path("thinking").path("clear_thinking").asBoolean(true));
            if (provider == ModelProvider.DEEPSEEK) assertEquals("disabled", body.path("thinking").path("type").asText());
            if (provider == ModelProvider.STEP) assertEquals("deepseek-style", body.path("reasoning_format").asText());
            if (provider == ModelProvider.KIMI) assertFalse(body.has("temperature"));
            assertEquals(customModel, client.getModelName());
        }
    }

    @Test
    void genericCredentialsStayBoundAndProcessAliasesWinOverDotEnv() throws Exception {
        Files.writeString(directory.resolve(".env"), """
                GLM_API_KEY=file-glm-key
                GLM_MODEL=file-model
                GLM_BASE_URL=https://file.example/v4
                MOONSHOT_API_KEY=file-kimi-key
                """);
        var config = AgentConfig.load(directory, Map.of("LLM_PROVIDER", "GLM", "LLM_API_KEY", "process-key",
                "LLM_BASE_URL", "https://process.example/v1", "LLM_MODEL", "process-model"));
        assertEquals("process-key", config.chat(ModelProvider.GLM).apiKey());
        assertEquals("https://process.example/v1", config.chat(ModelProvider.GLM).baseUrl());
        assertEquals("process-model", LlmClientFactory.createFromConfig(config).getModelName());
        assertEquals("file-kimi-key", config.chat(ModelProvider.KIMI).apiKey());
        assertEquals(ModelProvider.KIMI.defaultModel(), config.chat(ModelProvider.KIMI).model());
        assertThrows(ConfigException.class, () -> LlmClientFactory.create("step", config));
        assertThrows(ConfigException.class, () -> LlmClientFactory.create("deepseek", config));
        assertFalse(config.chat(ModelProvider.GLM).toString().contains("process-key"));
    }

    @Test
    void explicitStartupPrecedesSavedChoiceAndUnavailableSavedChoiceFallsBack() {
        var saved = State.EMPTY.select(new Selection("kimi", "custom-kimi"));
        var notices = new ArrayList<String>();
        var savedAvailable = AgentConfig.load(directory, Map.of("KIMI_API_KEY", "kimi-key", "DEEPSEEK_API_KEY", "deep-key"));
        assertEquals(saved.selected(), LlmClientFactory.startupSelection(savedAvailable, saved, notices::add));
        var explicit = AgentConfig.load(directory, Map.of("LLM_PROVIDER", "mock", "KIMI_API_KEY", "kimi-key"));
        assertEquals("mock", LlmClientFactory.startupSelection(explicit, saved, notices::add).provider());
        var missing = AgentConfig.load(directory, Map.of("DEEPSEEK_API_KEY", "deep-key"));
        assertEquals("deepseek", LlmClientFactory.startupSelection(missing, saved, notices::add).provider());
        assertEquals(1, notices.size());
        assertTrue(notices.get(0).contains("KIMI_API_KEY"));
    }

    @Test
    void validatesCredentialsLocallyWithoutEchoingInvalidValue() {
        var config = AgentConfig.load(directory, Map.of("GLM_API_KEY", "invalid-秘密"));
        var error = assertThrows(ConfigException.class, () -> LlmClientFactory.create("glm", config));
        assertFalse(error.getMessage().contains("invalid"));
    }

    @Test
    void overridingStartupProviderDoesNotRebindFileAliases() throws Exception {
        Files.writeString(directory.resolve(".env"), "LLM_API_KEY=legacy-key\nLLM_BASE_URL=https://legacy.example/v1\n"
                + "LLM_MODEL=legacy-model\n");
        var config = AgentConfig.load(directory, Map.of("LLM_PROVIDER", "glm", "GLM_API_KEY", "glm-key"));
        assertEquals("glm-key", config.chat(ModelProvider.GLM).apiKey());
        assertEquals(ModelProvider.GLM.baseUrl(), config.chat(ModelProvider.GLM).baseUrl());
        assertEquals(ModelProvider.GLM.defaultModel(), config.chat(ModelProvider.GLM).model());
        assertEquals("legacy-key", config.chat(ModelProvider.DEEPSEEK).apiKey());
        assertEquals("https://legacy.example/v1", config.chat(ModelProvider.DEEPSEEK).baseUrl());
        assertEquals("legacy-model", config.chat(ModelProvider.DEEPSEEK).model());
    }

    @Test
    void invalidEndpointForAnUnusedProviderDoesNotPreventStartup() {
        var config = AgentConfig.load(directory, Map.of("GLM_API_KEY", "glm-key", "GLM_BASE_URL", "file:///bad"));
        assertInstanceOf(MockClient.class, LlmClientFactory.createFromConfig(config));
        assertThrows(ConfigException.class, () -> LlmClientFactory.create("glm", config));
    }
}
