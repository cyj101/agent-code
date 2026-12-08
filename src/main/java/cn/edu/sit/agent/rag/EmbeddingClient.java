package cn.edu.sit.agent.rag;

import cn.edu.sit.agent.runtime.CancellationContext;
import cn.edu.sit.agent.util.Json;
import com.fasterxml.jackson.databind.JsonNode;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

public final class EmbeddingClient
{
    static final int BATCH_SIZE = 32;
    private static final int MAX_INPUT_CHARS = 2000;
    private static final int MAX_RESPONSE_BYTES = 16 * 1024 * 1024;
    private static final int DUMMY_DIMENSIONS = 256;
    private static final Pattern DUMMY_TOKEN = Pattern.compile("[\\p{IsHan}]|[\\p{L}\\p{N}_$]+");
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false).connectTimeout(Duration.ofSeconds(5))
            .readTimeout(Duration.ofSeconds(30)).callTimeout(Duration.ofSeconds(35)).build();

    private final String provider;
    private final String model;
    private final HttpUrl baseUrl;
    private final String apiKey;
    private volatile boolean ollamaBatchUnsupported;

    public EmbeddingClient(String provider, String model, String baseUrl, String apiKey)
    {
        this.provider = provider == null || provider.isBlank() ? "dummy" : provider.strip().toLowerCase(Locale.ROOT);
        String defaultModel;
        String defaultUrl;
        switch (this.provider)
        {
            case "dummy" ->
            {
                this.model = "hash-v1";
                this.baseUrl = null;
                this.apiKey = null;
                return;
            }
            case "ollama" ->
            {
                defaultModel = "nomic-embed-text";
                defaultUrl = "http://127.0.0.1:11434";
            }
            case "openai" ->
            {
                defaultModel = "text-embedding-3-small";
                defaultUrl = "https://api.openai.com/v1";
            }
            default -> throw new IllegalArgumentException("EMBEDDING_PROVIDER 仅支持 dummy、ollama、openai");
        }
        this.model = model == null || model.isBlank() ? defaultModel : model.strip();
        HttpUrl parsed = HttpUrl.parse(baseUrl == null || baseUrl.isBlank() ? defaultUrl : baseUrl.strip());
        if (parsed == null || !parsed.username().isEmpty() || !parsed.password().isEmpty()
                || parsed.query() != null || parsed.fragment() != null)
        {
            throw new IllegalArgumentException("EMBEDDING_BASE_URL 必须是 HTTP/HTTPS 地址，且不含凭据、查询参数或片段");
        }
        this.baseUrl = parsed;
        this.apiKey = apiKey;
    }

    public String provider()
    {
        return provider;
    }

    String identity()
    {
        String endpoint = baseUrl == null ? "" : baseUrl.toString().replaceAll("/+$", "");
        return provider + "\n" + model + "\n" + endpoint;
    }

    public float[] embed(String text) throws IOException
    {
        return embedAll(java.util.Collections.singletonList(text)).get(0);
    }

    public List<float[]> embedAll(List<String> texts) throws IOException
    {
        float[][] output = new float[texts.size()][];
        var inputs = new ArrayList<String>(BATCH_SIZE);
        var slots = new ArrayList<Integer>(BATCH_SIZE);
        for (int slot = 0; slot < texts.size(); slot++)
        {
            CancellationContext.throwIfCancelled();
            String text = texts.get(slot);
            if (text == null || text.isBlank())
            {
                output[slot] = new float[0];
                continue;
            }
            inputs.add(inputPreview(text));
            slots.add(slot);
            if (slots.size() == BATCH_SIZE) fillBatch(inputs, slots, output);
        }
        if (!slots.isEmpty()) fillBatch(inputs, slots, output);
        int dimension = 0;
        for (float[] vector : output)
        {
            if (vector.length == 0) continue;
            if (dimension == 0) dimension = vector.length;
            if (vector.length != dimension) throw new IOException("Embedding 向量维度不一致");
        }
        return List.copyOf(Arrays.asList(output));
    }

    private void fillBatch(List<String> inputs, List<Integer> slots, float[][] output) throws IOException
    {
        List<float[]> vectors = switch (provider)
        {
            case "dummy" -> inputs.stream().map(EmbeddingClient::hashVector).toList();
            case "ollama" -> ollama(inputs);
            case "openai" -> openAi(inputs);
            default -> throw new IllegalStateException("Unvalidated embedding provider");
        };
        if (vectors.size() != slots.size()) throw new IOException("Embedding 返回的向量数量与请求不一致");
        for (int i = 0; i < slots.size(); i++) output[slots.get(i)] = vectors.get(i);
        inputs.clear();
        slots.clear();
    }

    private List<float[]> ollama(List<String> inputs) throws IOException
    {
        if (!ollamaBatchUnsupported)
        {
            try
            {
                JsonNode data = post("api/embed", Map.of("model", model, "input", inputs)).path("embeddings");
                if (!data.isArray()) throw new IOException("Ollama 返回的 embeddings 格式无效");
                var result = new ArrayList<float[]>(data.size());
                for (JsonNode item : data) result.add(vector(item));
                return result;
            } catch (OldOllamaEndpoint missing)
            {
                ollamaBatchUnsupported = true;
            }
        }
        var result = new ArrayList<float[]>(inputs.size());
        for (String text : inputs)
        {
            result.add(vector(post("api/embeddings", Map.of("model", model, "prompt", text)).path("embedding")));
        }
        return result;
    }

    private List<float[]> openAi(List<String> inputs) throws IOException
    {
        JsonNode data = post("embeddings", Map.of("model", model, "input", inputs)).path("data");
        if (!data.isArray() || data.size() != inputs.size()) throw new IOException("Embedding 返回 data 数量无效");
        float[][] ordered = new float[inputs.size()][];
        for (JsonNode item : data)
        {
            JsonNode index = item.path("index");
            if (!index.isIntegralNumber() || !index.canConvertToInt() || index.intValue() < 0
                    || index.intValue() >= ordered.length || ordered[index.intValue()] != null)
            {
                throw new IOException("Embedding 返回的 index 无效或重复");
            }
            ordered[index.intValue()] = vector(item.path("embedding"));
        }
        return Arrays.asList(ordered);
    }

    private JsonNode post(String endpoint, Map<String, ?> value) throws IOException
    {
        CancellationContext.throwIfCancelled();
        var builder = new Request.Builder().url(baseUrl.newBuilder().addPathSegments(endpoint).build())
                .post(RequestBody.create(Json.write(value), JSON));
        if (apiKey != null && !apiKey.isBlank())
        {
            try
            {
                builder.header("Authorization", "Bearer " + apiKey);
            } catch (IllegalArgumentException malformed)
            {
                throw new IOException("EMBEDDING_API_KEY 包含无效字符");
            }
        }
        var call = HTTP.newCall(builder.build());
        try (var cancellation = CancellationContext.onCancel(call::cancel); var response = call.execute())
        {
            if (response.body() == null) throw new IOException("Embedding 返回空响应");
            if (!response.isSuccessful())
            {
                if (response.code() == 404 && endpoint.equals("api/embed"))
                {
                    String description = new String(response.body().byteStream().readNBytes(64), StandardCharsets.UTF_8);
                    if (description.strip().equalsIgnoreCase("404 page not found")) throw new OldOllamaEndpoint();
                }
                throw new IOException("Embedding 请求失败（HTTP " + response.code() + "）");
            }
            byte[] bytes = response.body().byteStream().readNBytes(MAX_RESPONSE_BYTES + 1);
            if (bytes.length > MAX_RESPONSE_BYTES) throw new IOException("Embedding 响应超出大小限制");
            try
            {
                JsonNode result = Json.parse(new String(bytes, StandardCharsets.UTF_8));
                if (result == null || !result.isObject()) throw new IOException("Embedding 响应格式无效");
                return result;
            } catch (com.fasterxml.jackson.core.JsonProcessingException malformed)
            {
                throw new IOException("Embedding 响应不是有效 JSON");
            }
        }
    }

    private static float[] vector(JsonNode node) throws IOException
    {
        if (!node.isArray() || node.isEmpty() || node.size() > 16_384) throw new IOException("Embedding 向量格式无效");
        float[] result = new float[node.size()];
        for (int index = 0; index < result.length; index++)
        {
            JsonNode item = node.get(index);
            if (!item.isNumber() || !Float.isFinite(item.floatValue()))
            {
                throw new IOException("Embedding 向量包含无效数值");
            }
            result[index] = item.floatValue();
        }
        return result;
    }

    private static String inputPreview(String text)
    {
        if (text.length() <= MAX_INPUT_CHARS) return text;
        int end = Character.isHighSurrogate(text.charAt(MAX_INPUT_CHARS - 1)) ? MAX_INPUT_CHARS - 1 : MAX_INPUT_CHARS;
        return text.substring(0, end);
    }

    private static float[] hashVector(String text)
    {
        var tokens = DUMMY_TOKEN.matcher(text.toLowerCase(Locale.ROOT));
        float[] values = new float[DUMMY_DIMENSIONS];
        while (tokens.find())
        {
            int hash = tokens.group().hashCode();
            values[Math.floorMod(hash, DUMMY_DIMENSIONS)] += (hash & 256) == 0 ? 1 : -1;
        }
        return values;
    }

    private static final class OldOllamaEndpoint extends IOException
    {
    }
}
