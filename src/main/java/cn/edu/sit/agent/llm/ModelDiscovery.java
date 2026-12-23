package cn.edu.sit.agent.llm;

import cn.edu.sit.agent.config.AgentConfig;
import cn.edu.sit.agent.config.ConfigException;
import cn.edu.sit.agent.runtime.CancellationContext;
import cn.edu.sit.agent.util.Json;
import okhttp3.OkHttpClient;
import okhttp3.Request;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;

/** An explicit model-list request using the same endpoint and credentials as the selected provider. */
public final class ModelDiscovery {
    private static final int MAX_BYTES = 1024 * 1024;
    private static final int MAX_MODELS = 2000;
    private final OkHttpClient http = new OkHttpClient.Builder()
            .callTimeout(10, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).build();

    public List<String> discover(ModelProvider provider, AgentConfig config) throws IOException {
        if (provider == ModelProvider.MOCK) throw new ConfigException("mock 模型无需刷新。");
        var settings = LlmClientFactory.settings(provider, config);
        var request = new Request.Builder().url(AbstractOpenAiCompatibleClient.endpoint(settings, "/models"))
                .header("Authorization", "Bearer " + settings.apiKey()).get().build();
        CancellationContext.throwIfCancelled();
        var call = http.newCall(request);
        try (var registration = CancellationContext.onCancel(call::cancel)) {
            try (var response = call.execute()) {
                switch (response.code()) {
                    case 401, 403 -> throw new DiscoveryFailure("模型列表鉴权失败，请检查该供应商的 API Key。");
                    case 404, 405 -> throw new DiscoveryFailure("当前端点不提供模型列表，可用 /model add 手动登记。");
                    default -> {
                        if (!response.isSuccessful()) throw new DiscoveryFailure("模型列表请求失败，HTTP " + response.code() + "。");
                    }
                }
                if (response.body() == null) throw new DiscoveryFailure("模型列表响应为空。");
                byte[] bytes = response.body().byteStream().readNBytes(MAX_BYTES + 1);
                if (bytes.length > MAX_BYTES) throw new DiscoveryFailure("模型列表响应超过 1 MiB。");
                CancellationContext.throwIfCancelled();
                return decode(bytes);
            }
        } catch (DiscoveryFailure failure) {
            throw failure;
        } catch (InterruptedIOException failure) {
            CancellationContext.throwIfCancelled();
            throw new IOException("获取模型列表超时。");
        } catch (IOException failure) {
            CancellationContext.throwIfCancelled();
            throw new IOException("模型列表请求失败，请检查地址和连接。");
        }
    }

    private static List<String> decode(byte[] bytes) throws DiscoveryFailure {
        try {
            var root = Json.parse(new String(bytes, UTF_8));
            if (root == null || !root.path("data").isArray()) throw new DiscoveryFailure("模型列表缺少 data 数组。");
            var data = root.path("data");
            if (data.size() > MAX_MODELS) throw new DiscoveryFailure("模型列表超过 2000 个条目。");
            var models = new LinkedHashSet<String>();
            for (var item : data) {
                var id = item.path("id");
                if (!id.isTextual() || !ModelCatalog.validModelId(id.textValue()))
                    throw new DiscoveryFailure("模型列表包含无效 ID。");
                models.add(id.textValue());
            }
            return List.copyOf(models);
        } catch (com.fasterxml.jackson.core.JsonProcessingException malformed) {
            throw new DiscoveryFailure("模型列表响应不是有效 JSON。");
        }
    }

    private static final class DiscoveryFailure extends IOException {
        private DiscoveryFailure(String message) { super(message); }
    }
}
