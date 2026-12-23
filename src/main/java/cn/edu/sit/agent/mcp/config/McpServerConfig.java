package cn.edu.sit.agent.mcp.config;

import cn.edu.sit.agent.mcp.transport.McpTransport;
import cn.edu.sit.agent.mcp.transport.StdioTransport;
import cn.edu.sit.agent.mcp.transport.StreamableHttpTransport;
import okhttp3.HttpUrl;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public record McpServerConfig(String command, List<String> args, Map<String, String> env, String url, Map<String, String> headers) {
    private static final Pattern VARIABLE = Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*)}");
    private static final Set<String> RESERVED_HEADERS = Set.of("host", "accept", "content-type", "content-length", "connection",
            "transfer-encoding", "upgrade", "cookie", "proxy-authorization", "mcp-session-id", "mcp-protocol-version");

    public McpServerConfig {
        args = List.copyOf(args);
        env = Map.copyOf(env);
        headers = Map.copyOf(headers);
        if ((command == null) == (url == null) || command != null && (command.isBlank() || !headers.isEmpty())
                || url != null && (url.isBlank() || !env.isEmpty() || !args.isEmpty()))
            throw new IllegalArgumentException("MCP 配置需要且只能选择 stdio 或 HTTP。");
        var headerNames = new HashSet<String>();
        for (String header : headers.keySet()) {
            String lower = header.toLowerCase(Locale.ROOT);
            if (!header.matches("[A-Za-z0-9_-]{1,120}") || RESERVED_HEADERS.contains(lower) || !headerNames.add(lower))
                throw new IllegalArgumentException("MCP HTTP 配置包含不允许的请求头。");
        }
        for (String name : env.keySet()) if (!name.matches("[A-Za-z_][A-Za-z0-9_]{0,119}"))
            throw new IllegalArgumentException("MCP 进程环境变量名无效。");
        checkCredentialTemplates(env);
        checkCredentialTemplates(headers);
        if (url != null) endpoint(url);
    }

    public String type() { return command == null ? "http" : "stdio"; }

    public String approvalPreview() {
        if (command == null) return endpoint(url).toString();
        return "命令模板 " + printable(command) + "，参数模板 " + args.stream().map(McpServerConfig::printable).toList()
                + "，环境变量 " + env.size() + " 项";
    }

    public McpTransport transport(Path root, Function<String, String> values, Runnable onStderr) {
        if (command == null) {
            Map<String, String> expanded = expandMap(headers, values);
            for (String value : expanded.values()) {
                if (value.length() > 4096 || value.chars().anyMatch(c -> c < 0x20 || c >= 0x7f))
                    throw new IllegalArgumentException("MCP HTTP 请求头含有无效字符或超过长度限制。");
            }
            return new StreamableHttpTransport(endpoint(url), expanded);
        }
        Function<String, String> variables = name -> switch (name) {
            case "PROJECT_DIR" -> root.toAbsolutePath().normalize().toString();
            case "JAVA" -> Path.of(System.getProperty("java.home"), "bin",
                    File.separatorChar == '\\' ? "java.exe" : "java").toString();
            case "CLASSPATH" -> Arrays.stream(System.getProperty("java.class.path").split(Pattern.quote(File.pathSeparator)))
                    .map(part -> Path.of(part).toAbsolutePath().normalize().toString()).collect(Collectors.joining(File.pathSeparator));
            default -> values.apply(name);
        };
        var invocation = new ArrayList<String>();
        invocation.add(expand(command, variables));
        args.forEach(value -> invocation.add(expand(value, variables)));
        return new StdioTransport(invocation, root, expandMap(env, variables), onStderr);
    }

    private static Map<String, String> expandMap(Map<String, String> source, Function<String, String> values) {
        var result = new LinkedHashMap<String, String>();
        source.forEach((name, value) -> result.put(name, expand(value, values)));
        return result;
    }

    private static String expand(String template, Function<String, String> values) {
        Matcher matcher = VARIABLE.matcher(template);
        var expanded = new StringBuilder();
        while (matcher.find()) {
            String value = values.apply(matcher.group(1));
            if (value == null || value.isBlank()) throw new IllegalArgumentException("MCP 配置引用了未设置的环境变量。");
            matcher.appendReplacement(expanded, Matcher.quoteReplacement(value));
        }
        return matcher.appendTail(expanded).toString();
    }

    private static void checkCredentialTemplates(Map<String, String> pairs) {
        pairs.forEach((name, value) -> {
            String lower = name.toLowerCase(Locale.ROOT);
            if ((lower.equals("authorization") || lower.contains("token") || lower.contains("password") || lower.contains("secret")
                    || lower.contains("api_key") || lower.contains("api-key") || lower.contains("private_key"))
                    && !value.matches("(?:[A-Za-z]+ )?\\$\\{[A-Za-z_][A-Za-z0-9_]*}"))
                throw new IllegalArgumentException("MCP 凭据请使用环境变量引用。");
        });
    }

    private static HttpUrl endpoint(String value) {
        try {
            var raw = java.net.URI.create(value);
            HttpUrl address = HttpUrl.get(value);
            if (raw.getRawAuthority() == null || raw.getRawUserInfo() != null || raw.getRawQuery() != null || raw.getRawFragment() != null
                    || !address.isHttps() && !Set.of("localhost", "127.0.0.1", "::1").contains(address.host()))
                throw new IllegalArgumentException();
            return address;
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("MCP 地址需为 HTTPS 或本机 HTTP，且不带凭据、查询参数或片段。");
        }
    }

    private static String printable(String text) {
        String safe = text.replaceAll("[\\p{Cc}\\p{Cf}]", "?");
        return safe.substring(0, Math.min(safe.length(), 180));
    }

    @Override public String toString() { return "McpServerConfig[" + type() + "]"; }
}
