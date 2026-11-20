package cn.edu.sit.agent.llm;

import cn.edu.sit.agent.config.AgentConfig;
import cn.edu.sit.agent.config.ConfigException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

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
}
