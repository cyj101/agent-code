package cn.edu.sit.agent.config;

import cn.edu.sit.agent.llm.ModelProvider;

import java.io.BufferedReader;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Immutable startup configuration: environment, working-directory .env, defaults.
 */
public final class AgentConfig
{
    private final ModelProvider provider;
    private final boolean explicitChatSelection;
    private final Map<ModelProvider, ChatSettings> chat;
    private final Path agentHome;
    private final EmbeddingSettings embedding;
    private final WebSettings web;
    private final Function<String, String> configuredValue;

    private AgentConfig(ModelProvider provider, boolean explicitChatSelection, Map<ModelProvider, ChatSettings> chat,
                        Path agentHome, EmbeddingSettings embedding, WebSettings web, Function<String, String> configuredValue)
    {
        this.provider = provider;
        this.explicitChatSelection = explicitChatSelection;
        this.chat = Map.copyOf(chat);
        this.agentHome = agentHome;
        this.embedding = embedding;
        this.web = web;
        this.configuredValue = configuredValue;
    }

    public static AgentConfig load()
    {
        return load(Path.of("."), System.getenv());
    }

    /**
     * Explicit sources allow callers and tests to avoid changing process state.
     */
    public static AgentConfig load(Path workingDirectory, Map<String, String> environment)
    {
        Objects.requireNonNull(workingDirectory, "workingDirectory");
        Objects.requireNonNull(environment, "environment");
        Path root = workingDirectory.toAbsolutePath().normalize();
        Map<String, String> dotEnv = readDotEnv(root.resolve(".env"));

        String envProvider = firstNonBlank(environment.get("LLM_PROVIDER"));
        String fileProvider = firstNonBlank(dotEnv.get("LLM_PROVIDER"));
        ModelProvider fileAliasProvider = fileProvider == null ? ModelProvider.DEEPSEEK : ModelProvider.parse(fileProvider);
        ModelProvider defaultProvider = envProvider == null ? fileAliasProvider : ModelProvider.parse(envProvider);
        boolean explicit = envProvider != null || fileProvider != null;
        var chat = new EnumMap<ModelProvider, ChatSettings>(ModelProvider.class);
        for (ModelProvider candidate : ModelProvider.values())
        {
            if (candidate == ModelProvider.MOCK)
            {
                chat.put(candidate, new ChatSettings(null, null, candidate.defaultModel()));
                continue;
            }
            boolean envAlias = defaultProvider == candidate;
            boolean fileAlias = fileAliasProvider == candidate;
            String prefix = candidate.name();
            // The process can select another provider without moving the file's credentials to it.
            String key = firstNonBlank(providerKey(environment, candidate), envAlias ? environment.get("LLM_API_KEY") : null,
                    providerKey(dotEnv, candidate), fileAlias ? dotEnv.get("LLM_API_KEY") : null);
            String url = providerSetting(environment, dotEnv, prefix + "_BASE_URL", "LLM_BASE_URL", envAlias, fileAlias);
            String model = providerSetting(environment, dotEnv, prefix + "_MODEL", "LLM_MODEL", envAlias, fileAlias);
            if (candidate == defaultProvider)
            {
                explicit |= model != null;
                if (url != null) validateBaseUrl(url, prefix + "_BASE_URL / LLM_BASE_URL");
            }
            chat.put(candidate, new ChatSettings(key, firstNonBlank(url, candidate.baseUrl()),
                    firstNonBlank(model, candidate.defaultModel())));
        }

        String home = firstNonBlank(environment.get("AGENT_HOME"), dotEnv.get("AGENT_HOME"));
        Path agentHome;
        try
        {
            agentHome = home == null ? Path.of(System.getProperty("user.home"), ".agent")
                    : root.resolve(home);
            agentHome = agentHome.toAbsolutePath().normalize();
        } catch (InvalidPathException e)
        {
            throw new ConfigException("AGENT_HOME 不是有效路径");
        }
        var embedding = new EmbeddingSettings(
                firstNonBlank(environment.get("EMBEDDING_PROVIDER"), dotEnv.get("EMBEDDING_PROVIDER"), "dummy"),
                firstNonBlank(environment.get("EMBEDDING_MODEL"), dotEnv.get("EMBEDDING_MODEL")),
                firstNonBlank(environment.get("EMBEDDING_BASE_URL"), dotEnv.get("EMBEDDING_BASE_URL")),
                firstNonBlank(environment.get("EMBEDDING_API_KEY"), dotEnv.get("EMBEDDING_API_KEY")));
        var web = new WebSettings(
                firstNonBlank(environment.get("SEARCH_PROVIDER"), dotEnv.get("SEARCH_PROVIDER"), "stub"),
                firstNonBlank(environment.get("DEEPSEEK_SEARCH_API_KEY"), dotEnv.get("DEEPSEEK_SEARCH_API_KEY")),
                firstNonBlank(environment.get("ZHIPU_SEARCH_API_KEY"), dotEnv.get("ZHIPU_SEARCH_API_KEY")),
                hosts(firstNonBlank(environment.get("WEB_ALLOW_HOSTS"), dotEnv.get("WEB_ALLOW_HOSTS"))),
                hosts(firstNonBlank(environment.get("WEB_DENY_HOSTS"), dotEnv.get("WEB_DENY_HOSTS"))));
        Map<String, String> variables = new LinkedHashMap<>(dotEnv);
        environment.forEach((name, value) ->
        {
            if (value != null && !value.isBlank()) variables.put(name, value);
        });
        return new AgentConfig(defaultProvider, explicit, chat, agentHome, embedding, web, Map.copyOf(variables)::get);
    }

    private static List<String> hosts(String list)
    {
        if (list == null) return List.of();
        return Arrays.stream(list.split(",")).map(String::strip).filter(host -> !host.isEmpty()).toList();
    }

    private static String providerSetting(Map<String, String> environment, Map<String, String> dotEnv,
                                          String providerName, String alias, boolean envAlias, boolean fileAlias)
    {
        return firstNonBlank(environment.get(providerName), envAlias ? environment.get(alias) : null,
                dotEnv.get(providerName), fileAlias ? dotEnv.get(alias) : null);
    }

    private static String providerKey(Map<String, String> source, ModelProvider provider)
    {
        return firstNonBlank(source.get(provider.name() + "_API_KEY"),
                provider == ModelProvider.KIMI ? source.get("MOONSHOT_API_KEY") : null);
    }

    private static Map<String, String> readDotEnv(Path file)
    {
        if (Files.notExists(file))
        {
            return Map.of();
        }
        Map<String, String> values = new LinkedHashMap<>();
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8))
        {
            String line;
            int lineNumber = 0;
            while ((line = reader.readLine()) != null)
            {
                lineNumber++;
                if (lineNumber == 1 && line.startsWith("\uFEFF"))
                {
                    line = line.substring(1);
                }
                line = line.strip();
                if (line.isEmpty() || line.startsWith("#"))
                {
                    continue;
                }
                int equals = line.indexOf('=');
                if (equals < 1)
                {
                    throw syntaxError(lineNumber);
                }
                String key = line.substring(0, equals).strip();
                if (!key.matches("[A-Za-z_][A-Za-z0-9_]*"))
                {
                    throw syntaxError(lineNumber);
                }
                String rawValue = line.substring(equals + 1);
                String value = rawValue.strip();
                if (value.startsWith("#") && !rawValue.isEmpty()
                        && Character.isWhitespace(rawValue.charAt(0)))
                {
                    value = "";
                }
                if (value.startsWith("\"") || value.startsWith("'"))
                {
                    char quote = value.charAt(0);
                    int end = value.indexOf(quote, 1);
                    if (end < 0)
                    {
                        throw syntaxError(lineNumber);
                    }
                    String suffix = value.substring(end + 1).strip();
                    if (!suffix.isEmpty() && !suffix.startsWith("#"))
                    {
                        throw syntaxError(lineNumber);
                    }
                    value = value.substring(1, end);
                } else
                {
                    // A comment starts after whitespace, preserving '#' inside a value.
                    for (int i = 1; i < value.length(); i++)
                    {
                        if (value.charAt(i) == '#' && Character.isWhitespace(value.charAt(i - 1)))
                        {
                            value = value.substring(0, i).stripTrailing();
                            break;
                        }
                    }
                }
                values.put(key, value);
            }
        } catch (IOException e)
        {
            // Do not attach parser/decoder exceptions that could contain secret text.
            throw new ConfigException("无法以 UTF-8 读取工作目录中的 .env 文件");
        }
        return values;
    }

    private static ConfigException syntaxError(int lineNumber)
    {
        return new ConfigException(".env 第 " + lineNumber + " 行格式错误，请使用 KEY=VALUE 或成对引号");
    }

    private static void validateBaseUrl(String value, String name)
    {
        try
        {
            URI uri = new URI(value);
            if (("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null && uri.getUserInfo() == null
                    && uri.getQuery() == null && uri.getFragment() == null
                    && uri.getPort() <= 65535)
            {
                return;
            }
        } catch (URISyntaxException ignored)
        {
            // The exception includes the input; only expose the safe message below.
        }
        throw new ConfigException(name + " 必须是 HTTP/HTTPS 地址，且不含凭据、查询参数或片段");
    }

    private static String firstNonBlank(String... values)
    {
        for (String value : values)
        {
            if (value != null && !value.isBlank())
            {
                return value.strip();
            }
        }
        return null;
    }

    public String getProvider()
    {
        return provider.id();
    }

    public String getApiKey()
    {
        return chat(provider).apiKey();
    }

    public boolean hasApiKey()
    {
        return getApiKey() != null;
    }

    public String getBaseUrl()
    {
        return chat(provider).baseUrl();
    }

    public String getModel()
    {
        return chat(provider).model();
    }

    public boolean hasExplicitChatSelection()
    {
        return explicitChatSelection;
    }

    public ChatSettings chat(ModelProvider provider)
    {
        return chat.get(provider);
    }

    public void validateChatBaseUrl(ModelProvider provider)
    {
        validateBaseUrl(chat(provider).baseUrl(), provider.name() + "_BASE_URL / LLM_BASE_URL");
    }

    public record ChatSettings(String apiKey, String baseUrl, String model)
    {
        public boolean validApiKey()
        {
            return apiKey != null && !apiKey.isBlank() && apiKey.chars().allMatch(c -> c >= 0x20 && c < 0x7f);
        }

        @Override
        public String toString()
        {
            return "ChatSettings{key=" + (apiKey == null ? "未配置" : "****") + "}";
        }
    }

    public Path getAgentHome()
    {
        return agentHome;
    }

    public EmbeddingSettings embedding()
    {
        return embedding;
    }

    public WebSettings web()
    {
        return web;
    }

    public String configuredValue(String name)
    {
        return configuredValue.apply(name);
    }

    public record WebSettings(String searchProvider, String deepSeekSearchKey, String zhipuSearchKey,
                              List<String> allowHosts, List<String> denyHosts)
    {
        public WebSettings
        {
            allowHosts = List.copyOf(allowHosts);
            denyHosts = List.copyOf(denyHosts);
        }

        @Override
        public String toString()
        {
            return "WebSettings{searchProvider=" + searchProvider + "}";
        }
    }

    public record EmbeddingSettings(String provider, String model, String baseUrl, String apiKey)
    {
        @Override
        public String toString()
        {
            return "EmbeddingSettings{provider=" + provider + ", key=" + (apiKey == null ? "未配置" : "****") + "}";
        }
    }

    public String maskedApiKey()
    {
        return hasApiKey() ? "****" : "未配置";
    }

    @Override
    public String toString()
    {
        return "AgentConfig{provider=" + getProvider() + ", key=" + maskedApiKey() + "}";
    }
}
