package cn.edu.sit.agent.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AgentConfigTest {
    @TempDir
    Path directory;

    @Test
    void startsWithoutKeyUsingDefaultsAndDoesNotCreateRuntimeFiles() {
        AgentConfig config = AgentConfig.load(directory, Map.of());

        assertEquals("deepseek", config.getProvider());
        assertNull(config.getApiKey());
        assertFalse(config.hasApiKey());
        assertEquals("未配置", config.maskedApiKey());
        assertEquals("https://api.deepseek.com", config.getBaseUrl());
        assertEquals("deepseek-flash", config.getModel());
        assertEquals(Path.of(System.getProperty("user.home"), ".agent").toAbsolutePath().normalize(),
                config.getAgentHome());
        assertArrayEquals(new String[0], directory.toFile().list());
    }

    @Test
    void environmentOverridesDotEnvForAllSettingsIncludingKeyAlias() throws IOException {
        writeEnv("""
                DEEPSEEK_API_KEY=file-secret
                LLM_BASE_URL=https://file.example/v1
                LLM_MODEL=file-model
                AGENT_HOME=file-home
                """);

        AgentConfig config = AgentConfig.load(directory, Map.of(
                "LLM_API_KEY", " env-secret ",
                "LLM_BASE_URL", "https://env.example/v1",
                "LLM_MODEL", " env-model ",
                "AGENT_HOME", "env-home"));

        assertEquals("env-secret", config.getApiKey());
        assertEquals("https://env.example/v1", config.getBaseUrl());
        assertEquals("env-model", config.getModel());
        assertEquals(directory.resolve("env-home"), config.getAgentHome());
        assertFalse(Files.exists(config.getAgentHome()));
    }

    @Test
    void canonicalKeyWinsWithinEachSource() throws IOException {
        writeEnv("DEEPSEEK_API_KEY=file-canonical\nLLM_API_KEY=file-alias\n");

        assertEquals("env-canonical", AgentConfig.load(directory, Map.of(
                "DEEPSEEK_API_KEY", "env-canonical", "LLM_API_KEY", "env-alias")).getApiKey());
        assertEquals("file-canonical", AgentConfig.load(directory, Map.of()).getApiKey());
    }

    @Test
    void blankEnvironmentValuesFallBackToDotEnv() throws IOException {
        writeEnv("""
                DEEPSEEK_API_KEY=
                LLM_API_KEY=file-alias
                LLM_BASE_URL=https://file.example/v1
                LLM_MODEL=file-model
                AGENT_HOME=file-home
                """);

        AgentConfig config = AgentConfig.load(directory, Map.of(
                "DEEPSEEK_API_KEY", " ", "LLM_API_KEY", "\t",
                "LLM_BASE_URL", " ", "LLM_MODEL", " ", "AGENT_HOME", " "));

        assertEquals("file-alias", config.getApiKey());
        assertEquals("https://file.example/v1", config.getBaseUrl());
        assertEquals("file-model", config.getModel());
        assertEquals(directory.resolve("file-home"), config.getAgentHome());
    }

    @Test
    void emptyTemplateKeepsDefaults() throws IOException {
        writeEnv("DEEPSEEK_API_KEY=\nLLM_API_KEY=\nLLM_BASE_URL=\nLLM_MODEL=\nAGENT_HOME=\n");

        AgentConfig config = AgentConfig.load(directory, Map.of());

        assertFalse(config.hasApiKey());
        assertEquals("deepseek-flash", config.getModel());
        assertEquals("https://api.deepseek.com", config.getBaseUrl());
    }

    @Test
    void parsesUtf8BomQuotesCommentsEqualsAndDuplicateKeys() throws IOException {
        writeEnv("\uFEFF# local settings\n\n"
                + " LLM_API_KEY = 'sample=key#suffix' # safe test value\n"
                + "LLM_MODEL=old\n"
                + " LLM_MODEL = \"中文模型\" # comment\n"
                + "LLM_BASE_URL = https://example.com/v1 # comment\n"
                + "AGENT_HOME = 'local agent'\n");

        AgentConfig config = AgentConfig.load(directory, Map.of());

        assertEquals("sample=key#suffix", config.getApiKey());
        assertEquals("中文模型", config.getModel());
        assertEquals("https://example.com/v1", config.getBaseUrl());
        assertEquals(directory.resolve("local agent"), config.getAgentHome());
    }

    @Test
    void preservesUnquotedHashAndTreatsWhitespaceSeparatedHashAsComment() throws IOException {
        writeEnv("LLM_API_KEY=sample#suffix # comment\nLLM_MODEL= # use default\n");

        AgentConfig config = AgentConfig.load(directory, Map.of());

        assertEquals("sample#suffix", config.getApiKey());
        assertEquals("deepseek-flash", config.getModel());
    }

    @Test
    void doesNotExecuteShellExpansion() throws IOException {
        writeEnv("LLM_API_KEY='${TOKEN}$(command)'\n");

        assertEquals("${TOKEN}$(command)", AgentConfig.load(directory, Map.of()).getApiKey());
    }

    @Test
    void normalizesAbsoluteHomeWithoutCreatingIt() {
        Path home = directory.resolve("new-home");

        AgentConfig config = AgentConfig.load(directory,
                Map.of("AGENT_HOME", home.resolve("child").resolve("..").toString()));

        assertEquals(home, config.getAgentHome());
        assertFalse(Files.exists(home));
    }

    @ParameterizedTest
    @ValueSource(strings = {"secret-without-equals", "1KEY=secret", "=secret",
            "LLM_API_KEY='secret", "LLM_API_KEY=\"secret\" trailing"})
    void malformedDotEnvReportsLineWithoutExposingInput(String line) throws IOException {
        writeEnv("# comment\n" + line + "\n");

        ConfigException error = assertThrows(ConfigException.class,
                () -> AgentConfig.load(directory, Map.of()));

        assertTrue(error.getMessage().contains("第 2 行"));
        assertFalse(error.getMessage().contains("secret"));
        assertNull(error.getCause());
    }

    @ParameterizedTest
    @ValueSource(strings = {"file:///secret", "not-a-url-secret", "https://user:secret@example.com",
            "https://example.com?key=secret", "https://example.com#secret", "https://example.com/%secret",
            "https://example.com:65536/secret"})
    void invalidBaseUrlProducesSafeConfigException(String value) {
        ConfigException error = assertThrows(ConfigException.class,
                () -> AgentConfig.load(directory, Map.of("LLM_BASE_URL", value)));

        assertTrue(error.getMessage().contains("LLM_BASE_URL"));
        assertFalse(error.getMessage().contains("secret"));
        assertNull(error.getCause());
    }

    @Test
    void allowsHttpForFutureLocalTestServers() {
        assertEquals("http://localhost:12345/v1", AgentConfig.load(directory,
                Map.of("LLM_BASE_URL", "http://localhost:12345/v1")).getBaseUrl());
    }

    @Test
    void invalidHomeDoesNotLeakItsValue() {
        ConfigException error = assertThrows(ConfigException.class,
                () -> AgentConfig.load(directory, Map.of("AGENT_HOME", "secret\u0000home")));

        assertTrue(error.getMessage().contains("AGENT_HOME"));
        assertFalse(error.getMessage().contains("secret"));
        assertNull(error.getCause());
    }

    @Test
    void unreadableDotEnvIsNotSilentlyIgnored() throws IOException {
        Files.createDirectory(directory.resolve(".env"));

        ConfigException error = assertThrows(ConfigException.class,
                () -> AgentConfig.load(directory, Map.of()));

        assertTrue(error.getMessage().contains("读取"));
        assertNull(error.getCause());
    }

    @Test
    void invalidUtf8ProducesSafeConfigException() throws IOException {
        Files.write(directory.resolve(".env"), new byte[] {(byte) 0xC3, (byte) 0x28});

        assertThrows(ConfigException.class, () -> AgentConfig.load(directory, Map.of()));
    }

    @Test
    void diagnosticSummaryNeverContainsKeyOrKeyFragments() {
        String secret = "sample-private-key-12345";
        AgentConfig config = AgentConfig.load(directory, Map.of("LLM_API_KEY", secret));

        assertTrue(config.hasApiKey());
        assertEquals("****", config.maskedApiKey());
        assertEquals("AgentConfig{provider=deepseek, key=****}", config.toString());
        assertFalse(config.toString().contains(secret));
        assertFalse(config.toString().contains("12345"));
    }

    private void writeEnv(String contents) throws IOException {
        Files.writeString(directory.resolve(".env"), contents, StandardCharsets.UTF_8);
    }
}
