package cn.edu.sit.agent.web;

import cn.edu.sit.agent.runtime.CancellationContext;
import cn.edu.sit.agent.util.Json;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import static cn.edu.sit.agent.web.WebException.Reason.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Shared bounded transport for the two standalone search APIs.
 */
abstract class RemoteSearchProvider implements SearchProvider
{
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private final String key;
    private final HttpUrl endpoint;
    private final String keyName;
    private final WebTransport transport;

    RemoteSearchProvider(String key, String endpoint, String keyName, WebTransport transport)
    {
        this.key = key;
        this.endpoint = HttpUrl.get(endpoint);
        this.keyName = keyName;
        this.transport = transport;
    }

    @Override
    public final List<SearchResult> search(String query, int limit) throws IOException
    {
        if (key == null || key.isBlank())
            throw new WebException(DENIED, "搜索服务未配置 API Key，请设置 " + keyName + "，或选择 stub。");
        if (!key.chars().allMatch(ch -> ch >= 32 && ch < 127))
            throw new WebException(DENIED, "搜索 API Key 含有无效字符。");
        var request = new Request.Builder().url(endpoint).header("Authorization", "Bearer " + key)
                .header("Accept", "application/json").post(RequestBody.create(Json.write(payload(query, limit)), JSON)).build();
        return transport.request(request, WebTransport.deadline(), false, response -> deserialize(response, limit));
    }

    protected abstract Map<String, Object> payload(String query, int limit);

    protected abstract JsonNode items(JsonNode root);

    protected abstract Hit fields(JsonNode item);

    private List<SearchResult> deserialize(Response response, int limit) throws IOException
    {
        int status = response.code();
        if (status == 401 || status == 403) throw new WebException(DENIED, "搜索服务拒绝访问，请检查 Key 和服务权限。");
        if (status == 429) throw new WebException(RATE_LIMIT, "搜索服务限流，请稍后再试。");
        if (!response.isSuccessful()) throw new WebException(UPSTREAM, "搜索请求失败，HTTP " + status + "。");
        var body = response.body();
        if (body == null) throw new WebException(UPSTREAM, "搜索响应为空。");
        byte[] bytes = body.byteStream().readNBytes(WebFetcher.MAX_BYTES + 1);
        CancellationContext.throwIfCancelled();
        if (bytes.length > WebFetcher.MAX_BYTES) throw new WebException(TOO_LARGE, "搜索响应超过 2 MiB 上限。");
        JsonNode root;
        try
        {
            root = Json.parse(new String(bytes, UTF_8));
        } catch (JsonProcessingException malformed)
        {
            throw new WebException(UPSTREAM, "搜索响应不是有效 JSON。");
        }
        if (root == null || !root.isObject() || root.hasNonNull("error"))
            throw new WebException(UPSTREAM, "搜索服务未返回有效结果列表。");
        JsonNode items = items(root);
        if (!items.isArray()) throw new WebException(UPSTREAM, "搜索服务未返回有效结果列表。");
        var results = new ArrayList<SearchResult>();
        var seen = new HashSet<String>();
        for (var item : items)
        {
            if (results.size() >= limit) break;
            Hit hit = fields(item);
            if (hit.url().length() > 2048) continue;
            HttpUrl url;
            try
            {
                url = NetworkPolicy.httpUrl(hit.url());
            } catch (WebException malformed)
            {
                continue;
            }
            String link = url.toString();
            if (link.length() > 2048 || !seen.add(link)) continue;
            String title = WebText.limit(WebText.clean(hit.title()), 180);
            String snippet = WebText.limit(WebText.clean(hit.snippet()), 600);
            String source = WebText.limit(WebText.clean(hit.source()), 100);
            results.add(new SearchResult(results.size() + 1, title, link, snippet, source.isBlank() ? url.host() : source));
        }
        if (results.isEmpty() && !items.isEmpty()) throw new WebException(UPSTREAM, "搜索服务未返回可用的网页来源。");
        return List.copyOf(results);
    }

    protected record Hit(String title, String url, String snippet, String source)
    {
    }
}
