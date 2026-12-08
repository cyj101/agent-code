package cn.edu.sit.agent.config;

import java.io.BufferedReader;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Immutable startup configuration: environment, working-directory .env, defaults. */
public final class AgentConfig {
    private static final String DEFAULT_BASE_URL = "https://api.deepseek.com";
    private static final String DEFAULT_MODEL = "deepseek-flash";

    private final String apiKey;
    private final String baseUrl;
    private final String model;
    private final Path agentHome;
    private final EmbeddingSettings embedding;

    private AgentConfig(String apiKey, String baseUrl, String model, Path agentHome, EmbeddingSettings embedding) {
        this.apiKey = apiKey;
        this.baseUrl = baseUrl;
        this.model = model;
        this.agentHome = agentHome;
        this.embedding = embedding;
    }

    public static AgentConfig load() {
        return load(Path.of("."), System.getenv());
    }

    /** Explicit sources allow callers and tests to avoid changing process state. */
    public static AgentConfig load(Path workingDirectory, Map<String, String> environment) {
        Objects.requireNonNull(workingDirectory, "workingDirectory");
        Objects.requireNonNull(environment, "environment");
        Path root = workingDirectory.toAbsolutePath().normalize();
        Map<String, String> dotEnv = readDotEnv(root.resolve(".env"));

        // Source priority applies before alias priority: an environment alias beats .env.
        String apiKey = firstNonBlank(environment.get("DEEPSEEK_API_KEY"),
                environment.get("LLM_API_KEY"), dotEnv.get("DEEPSEEK_API_KEY"),
                dotEnv.get("LLM_API_KEY"));
        String baseUrl = firstNonBlank(environment.get("LLM_BASE_URL"),
                dotEnv.get("LLM_BASE_URL"), DEFAULT_BASE_URL);
        String model = firstNonBlank(environment.get("LLM_MODEL"),
                dotEnv.get("LLM_MODEL"), DEFAULT_MODEL);
        validateBaseUrl(baseUrl);

        String home = firstNonBlank(environment.get("AGENT_HOME"), dotEnv.get("AGENT_HOME"));
        Path agentHome;
        try {
            agentHome = home == null ? Path.of(System.getProperty("user.home"), ".agent")
                    : root.resolve(home);
            agentHome = agentHome.toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            throw new ConfigException("AGENT_HOME 不是有效路径");
        }
        var embedding = new EmbeddingSettings(
                firstNonBlank(environment.get("EMBEDDING_PROVIDER"), dotEnv.get("EMBEDDING_PROVIDER"), "dummy"),
                firstNonBlank(environment.get("EMBEDDING_MODEL"), dotEnv.get("EMBEDDING_MODEL")),
                firstNonBlank(environment.get("EMBEDDING_BASE_URL"), dotEnv.get("EMBEDDING_BASE_URL")),
                firstNonBlank(environment.get("EMBEDDING_API_KEY"), dotEnv.get("EMBEDDING_API_KEY")));
        return new AgentConfig(apiKey, baseUrl, model, agentHome, embedding);
    }

    private static Map<String, String> readDotEnv(Path file) {
        if (Files.notExists(file)) {
            return Map.of();
        }
        Map<String, String> values = new LinkedHashMap<>();
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            int lineNumber = 0;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                if (lineNumber == 1 && line.startsWith("\uFEFF")) {
                    line = line.substring(1);
                }
                line = line.strip();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                int equals = line.indexOf('=');
                if (equals < 1) {
                    throw syntaxError(lineNumber);
                }
                String key = line.substring(0, equals).strip();
                if (!key.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                    throw syntaxError(lineNumber);
                }
                String rawValue = line.substring(equals + 1);
                String value = rawValue.strip();
                if (value.startsWith("#") && !rawValue.isEmpty()
                        && Character.isWhitespace(rawValue.charAt(0))) {
                    value = "";
                }
                if (value.startsWith("\"") || value.startsWith("'")) {
                    char quote = value.charAt(0);
                    int end = value.indexOf(quote, 1);
                    if (end < 0) {
                        throw syntaxError(lineNumber);
                    }
                    String suffix = value.substring(end + 1).strip();
                    if (!suffix.isEmpty() && !suffix.startsWith("#")) {
                        throw syntaxError(lineNumber);
                    }
                    value = value.substring(1, end);
                } else {
                    // A comment starts after whitespace, preserving '#' inside a value.
                    for (int i = 1; i < value.length(); i++) {
                        if (value.charAt(i) == '#' && Character.isWhitespace(value.charAt(i - 1))) {
                            value = value.substring(0, i).stripTrailing();
                            break;
                        }
                    }
                }
                values.put(key, value);
            }
        } catch (IOException e) {
            // Do not attach parser/decoder exceptions that could contain secret text.
            throw new ConfigException("无法以 UTF-8 读取工作目录中的 .env 文件");
        }
        return values;
    }

    private static ConfigException syntaxError(int lineNumber) {
        return new ConfigException(".env 第 " + lineNumber + " 行格式错误，请使用 KEY=VALUE 或成对引号");
    }

    private static void validateBaseUrl(String value) {
        try {
            URI uri = new URI(value);
            if (("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null && uri.getUserInfo() == null
                    && uri.getQuery() == null && uri.getFragment() == null
                    && uri.getPort() <= 65535) {
                return;
            }
        } catch (URISyntaxException ignored) {
            // The exception includes the input; only expose the safe message below.
        }
        throw new ConfigException("LLM_BASE_URL 必须是 HTTP/HTTPS 地址，且不含凭据、查询参数或片段");
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.strip();
            }
        }
        return null;
    }

    public String getProvider() {
        return "deepseek";
    }

    public String getApiKey() {
        return apiKey;
    }

    public boolean hasApiKey() {
        return apiKey != null;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public String getModel() {
        return model;
    }

    public Path getAgentHome() {
        return agentHome;
    }

    public EmbeddingSettings embedding() {
        return embedding;
    }

    public record EmbeddingSettings(String provider, String model, String baseUrl, String apiKey) {
        @Override
        public String toString() {
            return "EmbeddingSettings{provider=" + provider + ", key=" + (apiKey == null ? "未配置" : "****") + "}";
        }
    }

    public String maskedApiKey() {
        return hasApiKey() ? "****" : "未配置";
    }

    @Override
    public String toString() {
        return "AgentConfig{provider=" + getProvider() + ", key=" + maskedApiKey() + "}";
    }
}
