package cn.edu.sit.agent.mcp.transport;

import cn.edu.sit.agent.mcp.jsonrpc.JsonRpcClient;
import cn.edu.sit.agent.runtime.CancellationContext;
import com.fasterxml.jackson.databind.JsonNode;
import okhttp3.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

public final class StreamableHttpTransport implements McpTransport {
    private static final String SESSION = "Mcp-Session-Id";
    private static final String VERSION = "MCP-Protocol-Version";
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private final OkHttpClient http;
    private final HttpUrl endpoint;
    private final Map<String, String> headers;
    private final Set<Call> active = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile Consumer<JsonNode> receive;
    private volatile Consumer<IOException> disconnect;
    private volatile String version;
    private volatile String session;

    public StreamableHttpTransport(HttpUrl endpoint, Map<String, String> headers) {
        this.endpoint = endpoint;
        this.headers = Map.copyOf(headers);
        var safe = new OkHttpClient.Builder().proxy(Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
                .retryOnConnectionFailure(false).connectTimeout(5, TimeUnit.SECONDS);
        if (!endpoint.isHttps() && "localhost".equals(endpoint.host())) {
            safe.dns(host -> List.of(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}),
                    InetAddress.getByAddress(new byte[]{0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1})));
        }
        http = safe.build();
    }

    @Override public synchronized void start(Consumer<JsonNode> listener, Consumer<IOException> onDisconnect) throws IOException {
        if (receive != null || closed.get()) throw new IOException("MCP HTTP 连接不能重复启动。");
        disconnect = onDisconnect;
        receive = listener;
    }

    @Override public boolean isOpen() { return receive != null && !closed.get(); }

    @Override public void negotiatedVersion(String negotiated) { version = negotiated; }

    @Override public void send(JsonNode message, long deadline) throws IOException {
        if (!isOpen()) throw new IOException("MCP HTTP 连接已关闭。");
        var id = message.get("id");
        boolean initializing = "initialize".equals(message.path("method").asText());
        String currentSession = session;
        var call = newCall(request(currentSession).post(RequestBody.create(Frames.encode(message), JSON)).build(), deadline);
        active.add(call);
        try (var cancel = CancellationContext.onCancel(call::cancel)) {
            CancellationContext.throwIfCancelled();
            if (!isOpen()) throw new IOException("MCP HTTP 连接已关闭。");
            try (Response response = call.execute()) {
                if (response.code() == 404 && currentSession != null) {
                    session = null;
                    closed.set(true);
                    var expired = new IOException("MCP HTTP 会话已失效，请重启该服务。");
                    disconnect.accept(expired);
                    active.forEach(other -> { if (other != call) other.cancel(); });
                    http.connectionPool().evictAll();
                    throw expired;
                }
                if (!response.isSuccessful()) throw new IOException("MCP HTTP 请求失败（" + response.code() + "）。");
                if (id == null) {
                    if (response.code() != 202 && response.code() != 204 && (response.body() == null || !response.body().source().exhausted()))
                        throw new IOException("MCP HTTP 通知响应无效。");
                    return;
                }
                var body = response.body();
                if (body == null || body.contentType() == null) throw new IOException("MCP HTTP 响应没有协议正文。");
                MediaType type = body.contentType();
                String media = type.type() + "/" + type.subtype();
                var answer = switch (media) {
                    case "application/json" -> readJson(body.byteStream(), id);
                    case "text/event-stream" -> readEvents(body.byteStream(), id);
                    default -> throw new IOException("MCP HTTP 响应类型无效。");
                };
                if (initializing && answer.has("result")) setSession(response.header(SESSION));
                receive.accept(answer);
            }
        } catch (InterruptedIOException interrupted) {
            CancellationContext.throwIfCancelled();
            throw new SocketTimeoutException("MCP HTTP 请求超时。");
        } catch (IOException failure) {
            CancellationContext.throwIfCancelled();
            throw failure;
        } finally {
            active.remove(call);
        }
    }

    private Request.Builder request(String currentSession) {
        var request = new Request.Builder().url(endpoint);
        headers.forEach(request::header);
        request.header("Accept", "application/json, text/event-stream");
        if (version != null) request.header(VERSION, version);
        if (currentSession != null) request.header(SESSION, currentSession);
        return request;
    }

    private Call newCall(Request request, long deadline) throws IOException {
        var sent = new AtomicBoolean();
        return http.newBuilder().callTimeout(JsonRpcClient.remaining(deadline), TimeUnit.NANOSECONDS)
                .addNetworkInterceptor(chain -> {
                    if (!sent.compareAndSet(false, true)) throw new IOException("MCP 未自动重发请求。");
                    return chain.proceed(chain.request());
                }).build().newCall(request);
    }

    private JsonNode readJson(InputStream input, JsonNode id) throws IOException {
        byte[] bytes = input.readNBytes(Frames.MAX_BYTES + 1);
        if (bytes.length > Frames.MAX_BYTES) throw new IOException("MCP HTTP 响应超过大小限制。");
        JsonNode answer = Frames.decode(bytes);
        if (matches(answer, id)) return answer;
        throw new IOException("MCP HTTP 响应 ID 不匹配。");
    }

    private JsonNode readEvents(InputStream input, JsonNode id) throws IOException {
        var data = new ByteArrayOutputStream();
        int total = 0;
        for (byte[] line; (line = Frames.line(input, Frames.MAX_BYTES)) != null; ) {
            total += line.length + 1;
            if (total > 2 * Frames.MAX_BYTES) throw new IOException("MCP SSE 响应超过大小限制。");
            int length = line.length > 0 && line[line.length - 1] == '\r' ? line.length - 1 : line.length;
            if (length == 0 && data.size() > 0) {
                JsonNode answer = Frames.decode(data.toByteArray());
                if (matches(answer, id)) return answer;
                data.reset();
            } else if (length >= 5 && line[0] == 'd' && line[1] == 'a' && line[2] == 't' && line[3] == 'a' && line[4] == ':') {
                if (data.size() > 0) data.write('\n');
                int start = length > 5 && line[5] == ' ' ? 6 : 5;
                data.write(line, start, length - start);
                if (data.size() > Frames.MAX_BYTES) throw new IOException("MCP SSE 事件超过大小限制。");
            }
        }
        throw new IOException("MCP SSE 流结束前未收到匹配响应。");
    }

    private static boolean matches(JsonNode answer, JsonNode id) {
        return !answer.has("method") && answer.path("id").isIntegralNumber() && answer.path("id").canConvertToLong()
                && answer.path("id").longValue() == id.longValue();
    }

    private void setSession(String id) throws IOException {
        if (id != null && (id.isEmpty() || id.length() > 512 || !id.chars().allMatch(c -> c >= 0x21 && c <= 0x7e)))
            throw new IOException("MCP HTTP 会话 ID 无效。");
        session = id;
    }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        active.forEach(Call::cancel);
        String id = session;
        session = null;
        if (id != null && version != null) {
            try (var ignored = newCall(request(id).delete().build(), System.nanoTime() + TimeUnit.SECONDS.toNanos(1)).execute()) {
                // Session deletion is optional for the server. Local close does not depend on it.
            } catch (IOException ignored) { }
        }
        http.connectionPool().evictAll();
    }
}
