package cn.edu.sit.agent.llm;

import cn.edu.sit.agent.config.AgentConfig.ChatSettings;
import cn.edu.sit.agent.runtime.CancellationContext;
import cn.edu.sit.agent.runtime.CancellationToken;
import cn.edu.sit.agent.util.Json;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import okhttp3.HttpUrl;
import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.BufferedSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Shared synchronous HTTP/SSE transport; all response state is local to an attempt. */
public abstract class AbstractOpenAiCompatibleClient implements LlmClient {
    private static final Logger LOG = LoggerFactory.getLogger(AbstractOpenAiCompatibleClient.class);
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final int MAX_EVENT_CHARS = 1_048_576;
    private static final int MAX_RESPONSE_CHARS = 4_194_304;
    private static final int MAX_TOOL_CALLS = 128;
    private static final OkHttpClient SHARED_HTTP_CLIENT = new OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .callTimeout(180, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .build();

    private final ChatSettings settings;
    private final ModelProfile profile;
    private final OkHttpClient httpClient;
    private final LlmRetryPolicy retryPolicy;
    private final HttpUrl endpoint;

    protected AbstractOpenAiCompatibleClient(ChatSettings settings, ModelProfile profile) {
        this(settings, profile, SHARED_HTTP_CLIENT, LlmRetryPolicy.defaults());
    }

    AbstractOpenAiCompatibleClient(ChatSettings settings, ModelProfile profile, OkHttpClient httpClient,
                                    LlmRetryPolicy retryPolicy) {
        this.settings = Objects.requireNonNull(settings);
        this.profile = Objects.requireNonNull(profile);
        this.retryPolicy = Objects.requireNonNull(retryPolicy);
        // Injected clients must obey the same explicit attempt/redirect policy.
        this.httpClient = Objects.requireNonNull(httpClient).newBuilder()
                .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build();
        this.endpoint = endpoint(settings, "/chat/completions");
    }

    static HttpUrl endpoint(ChatSettings settings, String suffix) {
        HttpUrl base = HttpUrl.get(settings.baseUrl());
        String path = base.encodedPath().replaceFirst("/+$", "");
        String chatSuffix = "/chat/completions";
        if (path.endsWith(chatSuffix)) path = path.substring(0, path.length() - chatSuffix.length());
        return base.newBuilder().encodedPath(path + suffix).build();
    }

    @Override
    public final String getModelName() {
        return settings.model();
    }

    @Override public final int maxContextWindow() {
        return profile.contextWindow() == null ? LlmClient.super.maxContextWindow() : profile.contextWindow();
    }

    @Override public final String promptCacheMode() {
        return profile.cacheMode() == null ? LlmClient.super.promptCacheMode() : profile.cacheMode();
    }

    @Override public final boolean supportsImageInput() { return Boolean.TRUE.equals(profile.imageInput()); }

    protected boolean sendsReasoningHistory() { return false; }

    private boolean effectiveReasoningHistory() {
        return profile.reasoningHistory() == null ? sendsReasoningHistory() : profile.reasoningHistory();
    }

    @Override
    public final ChatResponse chat(List<Message> messages, List<ToolSpec> tools, StreamSink sink) throws IOException {
        return request(messages, tools, sink, true);
    }

    @Override
    public final ChatResponse chatOnce(List<Message> messages, List<ToolSpec> tools, StreamSink sink) throws IOException {
        return request(messages, tools, sink, false);
    }

    private ChatResponse request(List<Message> messages, List<ToolSpec> tools, StreamSink sink, boolean allowRetry) throws IOException {
        if (settings.apiKey() == null) {
            throw new LlmException(LlmFailureClassifier.Category.AUTHENTICATION, "未配置 API Key");
        }
        if (!settings.validApiKey()) {
            // OkHttp's header-validation exception would include the original value.
            throw new LlmException(LlmFailureClassifier.Category.AUTHENTICATION, "API Key 含有无效字符");
        }
        if (messages == null || messages.isEmpty()) {
            throw new LlmException(LlmFailureClassifier.Category.INVALID_REQUEST, "消息列表不能为空");
        }
        StreamSink consumer = sink == null ? StreamSink.NO_OP : sink;
        String json = Json.write(buildRequestBody(List.copyOf(messages), tools == null ? List.of() : List.copyOf(tools)));
        Request request = new Request.Builder().url(endpoint)
                .header("Authorization", "Bearer " + settings.apiKey())
                .header("Accept", "text/event-stream")
                .post(RequestBody.create(json, JSON)).build();

        for (int attempt = 1; ; attempt++) {
            checkInterrupted();
            AttemptState state = new AttemptState(consumer);
            try {
                return executeAttempt(request, state);
            } catch (IOException failure) {
                CancellationContext.throwIfCancelled();
                if (!allowRetry || attempt >= retryPolicy.maxAttempts() || state.delivered || !retryPolicy.isRetryable(failure)) {
                    throw failure;
                }
                String retryAfter = failure instanceof LlmException typed ? typed.retryAfter() : null;
                long delay = retryPolicy.delayMillis(attempt, retryAfter);
                // Never log response bodies, request headers, prompts or raw exception messages.
                LOG.warn("LLM request failed before output delivery; retry attempt={}/{} delayMs={} category={}",
                        attempt + 1, retryPolicy.maxAttempts(), delay, LlmFailureClassifier.classify(failure));
                retryPolicy.pause(delay);
            }
        }
    }

    private Map<String, Object> buildRequestBody(List<Message> messages, List<ToolSpec> tools) throws LlmException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", settings.model());
        body.put("stream", true);
        body.put("stream_options", Map.of("include_usage", true));
        body.put("temperature", 0.7);
        List<Map<String, Object>> serializedMessages = new ArrayList<>();
        for (Message message : messages) {
            if (!message.imageParts().isEmpty()) {
                throw new LlmException(LlmFailureClassifier.Category.INVALID_REQUEST, "本阶段尚不支持图片输入");
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("role", message.role());
            item.put("content", message.content());
            if (effectiveReasoningHistory() && "assistant".equals(message.role()) && message.reasoningContent() != null
                    && !message.reasoningContent().isBlank()) {
                item.put("reasoning_content", message.reasoningContent());
            }
            if (!message.toolCalls().isEmpty()) {
                List<Map<String, Object>> calls = new ArrayList<>();
                for (ToolCall call : message.toolCalls()) {
                    calls.add(Map.of("id", call.id(), "type", "function", "function",
                            Map.of("name", call.name(), "arguments", call.arguments())));
                }
                item.put("tool_calls", calls);
            }
            if (message.toolCallId() != null) {
                item.put("tool_call_id", message.toolCallId());
            }
            serializedMessages.add(item);
        }
        body.put("messages", serializedMessages);
        if (!tools.isEmpty()) {
            List<Map<String, Object>> serializedTools = new ArrayList<>();
            for (ToolSpec tool : tools) {
                serializedTools.add(Map.of("type", "function", "function", Map.of(
                        "name", tool.name(), "description", tool.description(), "parameters", tool.parameters())));
            }
            body.put("tools", serializedTools);
        }
        customizeRequestBody(body);
        return body;
    }

    protected void customizeRequestBody(Map<String, Object> body) {
    }

    private ChatResponse executeAttempt(Request request, AttemptState state) throws IOException {
        Call call = httpClient.newCall(request);
        try (CancellationToken.Registration ignored = CancellationContext.onCancel(call::cancel);
             Response response = call.execute()) {
            CancellationContext.throwIfCancelled();
            if (!response.isSuccessful()) {
                throw LlmException.http(response.code(), response.header("Retry-After"));
            }
            ResponseBody body = response.body();
            if (body == null) {
                throw protocolError();
            }
            BufferedSource source = body.source();
            StringBuilder event = new StringBuilder();
            boolean firstLine = true;
            String line;
            while ((line = source.readUtf8Line()) != null) {
                checkInterrupted();
                if (firstLine && line.startsWith("\uFEFF")) {
                    line = line.substring(1);
                }
                firstLine = false;
                if (line.isEmpty()) {
                    if (event.length() > 0) {
                        boolean done = state.accept(event.toString());
                        event.setLength(0);
                        if (done) {
                            break;
                        }
                    }
                } else if (line.startsWith("data:")) {
                    String data = line.substring(5);
                    if (data.startsWith(" ")) {
                        data = data.substring(1);
                    }
                    if (event.length() > 0) {
                        event.append('\n');
                    }
                    event.append(data);
                    if (event.length() > MAX_EVENT_CHARS) {
                        throw protocolError();
                    }
                }
                // SSE comments and other fields do not carry model output.
            }
            if (event.length() > 0) {
                state.accept(event.toString());
            }
            return state.finish();
        }
    }

    private static void checkInterrupted() throws InterruptedIOException {
        CancellationContext.throwIfCancelled();
    }

    private static LlmException protocolError() {
        return new LlmException(LlmFailureClassifier.Category.INVALID_RESPONSE, "LLM 返回了无效的流式数据");
    }

    private static String optionalText(JsonNode node) throws LlmException {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return "";
        }
        if (!node.isTextual()) {
            throw protocolError();
        }
        return node.textValue();
    }

    private static final class AttemptState {
        private final StreamSink sink;
        private final StringBuilder content = new StringBuilder();
        private final StringBuilder reasoning = new StringBuilder();
        private final Map<Integer, ToolAccumulator> tools = new TreeMap<>();
        private String finishReason;
        private Usage usage;
        private boolean done;
        private boolean delivered;
        private long accumulatedChars;

        private AttemptState(StreamSink sink) {
            this.sink = sink;
        }

        private boolean accept(String raw) throws IOException {
            String payload = raw.strip();
            if (payload.isEmpty()) {
                return false;
            }
            if ("[DONE]".equals(payload)) {
                done = true;
                return true;
            }
            JsonNode root;
            try {
                root = Json.parse(payload);
            } catch (JsonProcessingException e) {
                throw protocolError();
            }
            if (root == null || !root.isObject()) {
                throw protocolError();
            }
            JsonNode error = root.get("error");
            if (error != null && !error.isNull()) {
                throw streamingError(error);
            }
            readUsage(root.path("usage"));
            JsonNode choices = root.path("choices");
            if (!choices.isArray()) {
                throw protocolError();
            }
            if (choices.isEmpty()) {
                return false;
            }
            JsonNode choice = choices.get(0);
            String finish = optionalText(choice.get("finish_reason"));
            if (!finish.isBlank()) {
                if (finishReason != null && !finishReason.equals(finish)) {
                    throw protocolError();
                }
                finishReason = finish;
            }
            JsonNode delta = choice.path("delta");
            if (!delta.isMissingNode() && !delta.isNull() && !delta.isObject()) {
                throw protocolError();
            }
            String reasoningDelta = optionalText(delta.get("reasoning_content"));
            if (!reasoningDelta.isEmpty()) {
                account(reasoningDelta);
                reasoning.append(reasoningDelta);
                deliver(reasoningDelta, true);
            }
            String contentDelta = optionalText(delta.get("content"));
            if (!contentDelta.isEmpty()) {
                account(contentDelta);
                content.append(contentDelta);
                deliver(contentDelta, false);
            }
            mergeTools(delta.get("tool_calls"));
            return false;
        }

        private void deliver(String text, boolean isReasoning) {
            // Mark before invoking a callback: it could emit output and then throw.
            delivered |= sink != StreamSink.NO_OP;
            if (isReasoning) {
                sink.onReasoningDelta(text);
            } else {
                sink.onContentDelta(text);
            }
        }

        private void account(String text) throws LlmException {
            accumulatedChars += text.length();
            if (accumulatedChars > MAX_RESPONSE_CHARS) {
                throw protocolError();
            }
        }

        private void readUsage(JsonNode node) {
            JsonNode input = node.path("prompt_tokens");
            JsonNode output = node.path("completion_tokens");
            if (nonNegativeLong(input) && nonNegativeLong(output)) {
                usage = new Usage(input.longValue(), output.longValue());
            }
        }

        private boolean nonNegativeLong(JsonNode node) {
            return node.isIntegralNumber() && node.canConvertToLong() && node.longValue() >= 0;
        }

        private void mergeTools(JsonNode deltas) throws LlmException {
            if (deltas == null || deltas.isNull()) {
                return;
            }
            if (!deltas.isArray()) {
                throw protocolError();
            }
            for (JsonNode delta : deltas) {
                JsonNode indexNode = delta.path("index");
                if (!indexNode.isIntegralNumber() || !indexNode.canConvertToInt() || indexNode.intValue() < 0) {
                    throw protocolError();
                }
                int index = indexNode.intValue();
                if (!tools.containsKey(index) && tools.size() >= MAX_TOOL_CALLS) {
                    throw protocolError();
                }
                ToolAccumulator tool = tools.computeIfAbsent(index, ignored -> new ToolAccumulator());
                String id = optionalText(delta.get("id"));
                if (!id.isBlank()) {
                    if (tool.id != null && !tool.id.equals(id)) {
                        throw protocolError();
                    }
                    tool.id = id;
                }
                JsonNode function = delta.path("function");
                if (!function.isMissingNode() && !function.isNull() && !function.isObject()) {
                    throw protocolError();
                }
                String name = optionalText(function.get("name"));
                String arguments = optionalText(function.get("arguments"));
                account(name);
                account(arguments);
                tool.name.append(name);
                tool.arguments.append(arguments);
            }
        }

        private ChatResponse finish() throws LlmException {
            if (!done && finishReason == null) {
                throw new LlmException(LlmFailureClassifier.Category.TRANSIENT, "LLM 流式响应在完成标记前中断");
            }
            List<ToolCall> calls = new ArrayList<>();
            for (Map.Entry<Integer, ToolAccumulator> entry : tools.entrySet()) {
                ToolAccumulator tool = entry.getValue();
                if (tool.name.toString().isBlank()) {
                    throw protocolError();
                }
                if (tool.id == null) {
                    tool.id = "call_" + UUID.randomUUID();
                    LOG.warn("Tool call index={} arrived without ID; assigned local ID", entry.getKey());
                }
                calls.add(new ToolCall(tool.id, tool.name.toString(), tool.arguments.toString()));
            }
            if (content.isEmpty() && reasoning.isEmpty() && calls.isEmpty() && !"content_filter".equals(finishReason)) {
                throw protocolError();
            }
            return new ChatResponse(content.toString(), reasoning.toString(), calls, finishReason, usage);
        }

        private LlmException streamingError(JsonNode error) {
            JsonNode code = error.path("code");
            if (code.isIntegralNumber() && code.canConvertToInt()) {
                return LlmException.http(code.intValue(), null);
            }
            String type = code.isTextual() ? code.textValue() : "";
            LlmFailureClassifier.Category category = switch (type) {
                case "rate_limit_exceeded", "server_error", "service_unavailable", "overloaded_error" ->
                        LlmFailureClassifier.Category.TRANSIENT;
                case "invalid_api_key", "authentication_error" -> LlmFailureClassifier.Category.AUTHENTICATION;
                default -> LlmFailureClassifier.Category.INVALID_RESPONSE;
            };
            return new LlmException(category, "LLM 流返回错误事件");
        }
    }

    private static final class ToolAccumulator {
        private String id;
        private final StringBuilder name = new StringBuilder();
        private final StringBuilder arguments = new StringBuilder();
    }
}
