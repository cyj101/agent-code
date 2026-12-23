package cn.edu.sit.agent.web;

import cn.edu.sit.agent.runtime.CancellationContext;
import okhttp3.HttpUrl;
import okhttp3.Request;
import okhttp3.Response;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;

import static cn.edu.sit.agent.web.WebException.Reason.*;

public final class WebFetcher implements PageFetcher
{
    public static final int MAX_TEXT_CHARS = 12_000;
    static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAX_REDIRECTS = 3;
    private static final Set<Integer> REDIRECTS = Set.of(301, 302, 303, 307, 308);
    private static final Set<String> HTML_TYPES = Set.of("text/html", "application/xhtml+xml");
    private static final Set<String> TEXT_TYPES = Set.of("text/plain", "text/markdown");
    private final WebTransport transport;
    private final int maxBytes;
    private final HtmlExtractor extractor = new HtmlExtractor();

    public WebFetcher(NetworkPolicy policy)
    {
        this(new WebTransport(policy), MAX_BYTES);
    }

    WebFetcher(WebTransport transport, int maxBytes)
    {
        this.transport = transport;
        this.maxBytes = maxBytes;
    }

    @Override
    public FetchResult fetchPage(String input, int maxChars) throws IOException
    {
        if (maxChars < 1 || maxChars > MAX_TEXT_CHARS)
            throw new WebException(INVALID_INPUT, "网页正文长度超出允许范围。");
        HttpUrl current = NetworkPolicy.httpUrl(input);
        long deadline = WebTransport.deadline();
        var visited = new HashSet<HttpUrl>();
        for (int redirects = 0; ; redirects++)
        {
            if (!visited.add(current)) throw new WebException(UPSTREAM, "网页发生重定向循环。");
            var request = new Request.Builder().url(current).header("User-Agent", "agent-backend-web/1.0")
                    .header("Accept", "text/html,application/xhtml+xml,text/plain,text/markdown").get().build();
            Hop hop = transport.request(request, deadline, true, response -> read(response, maxChars));
            if (hop.page() != null) return hop.page();
            if (redirects >= MAX_REDIRECTS) throw new WebException(UPSTREAM, "网页重定向超过 3 次。");
            if (hop.location().length() > NetworkPolicy.MAX_URL_CHARS || hop.location().indexOf('\\') >= 0
                    || hop.location().chars().anyMatch(ch -> ch <= 32 || ch == 127))
                throw new WebException(INVALID_INPUT, "网页重定向地址无效。");
            HttpUrl resolved = current.resolve(hop.location());
            if (resolved == null) throw new WebException(INVALID_INPUT, "网页重定向地址无效。");
            HttpUrl next = NetworkPolicy.httpUrl(resolved.toString());
            if (current.isHttps() && !next.isHttps()) throw new WebException(DENIED, "禁止网页从 HTTPS 重定向到 HTTP。");
            current = next;
        }
    }

    private Hop read(Response response, int maxChars) throws IOException
    {
        int status = response.code();
        if (REDIRECTS.contains(status))
        {
            String location = response.header("Location");
            if (location == null || location.isBlank()) throw new WebException(UPSTREAM, "网页重定向缺少地址。");
            return new Hop(location, null);
        }
        if (!response.isSuccessful() || status == 206)
            throw new WebException(UPSTREAM, "网页抓取失败，HTTP " + status + "。");
        var body = response.body();
        if (body == null) throw new WebException(UPSTREAM, "网页响应没有正文。");
        var type = body.contentType();
        String media = type == null ? "" : type.type() + "/" + type.subtype();
        boolean html = HTML_TYPES.contains(media);
        if (!html && !TEXT_TYPES.contains(media))
            throw new WebException(UPSTREAM, "网页响应类型不受支持，仅接受 HTML 或纯文本。");
        String encoding = response.header("Content-Encoding", "identity");
        if (!"identity".equalsIgnoreCase(encoding)) throw new WebException(UPSTREAM, "网页响应使用了不支持的内容编码。");
        byte[] bytes = body.byteStream().readNBytes(maxBytes + 1);
        CancellationContext.throwIfCancelled();
        int length = Math.min(bytes.length, maxBytes);
        Charset charset = type.charset(null);
        HtmlExtractor.Extracted content = html ? extractor.extract(new ByteArrayInputStream(bytes, 0, length),
                charset == null ? null : charset.name()) : new HtmlExtractor.Extracted("",
                WebText.clean(new String(bytes, 0, length, charset == null ? StandardCharsets.UTF_8 : charset)));
        if (content.text().isBlank()) throw new WebException(UPSTREAM, "网页没有可提取的正文。");
        var page = new FetchResult(response.request().url().toString(), WebText.limit(content.title(), 160),
                WebText.limit(content.text(), maxChars), bytes.length > maxBytes || content.text().length() > maxChars);
        return new Hop(null, page);
    }

    private record Hop(String location, FetchResult page)
    {
    }
}
