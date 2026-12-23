package cn.edu.sit.agent.web;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static cn.edu.sit.agent.web.WebException.Reason.*;
import static org.junit.jupiter.api.Assertions.*;

class WebFetcherTest {
    @Test void followsRelativeRedirectAndReturnsFinalUrlAndClippedText() throws Exception {
        var requests = new ArrayList<Request>();
        var fetcher = fixture(8192, chain -> {
            var request = chain.request();
            requests.add(request);
            if (request.url().encodedPath().equals("/start")) return redirect(request, "/article");
            return response(request, "text/html; charset=utf-8", "<title>测试标题</title><main>这里是需要截断的正文。</main>");
        });
        var result = fetcher.fetchPage("https://docs.example/start#section", 5);
        assertEquals("https://docs.example/article", result.url());
        assertEquals("测试标题", result.title());
        assertEquals("这里是需要", result.text());
        assertTrue(result.truncated());
        assertEquals(2, requests.size());
        for (Request request : requests) {
            assertEquals("GET", request.method());
            assertNull(request.header("Authorization"));
            assertNull(request.header("Cookie"));
        }
    }

    @Test void eachRedirectGoesThroughNetworkPolicy() throws Exception {
        var requests = new ArrayList<String>();
        var fetcher = fixture(8192, chain -> {
            requests.add(chain.request().url().host());
            return redirect(chain.request(), "https://private.example/article");
        });
        var rejected = assertThrows(WebException.class, () -> fetcher.fetchPage("https://docs.example/start", 40));
        assertEquals(DENIED, rejected.reason());
        assertEquals(List.of("docs.example"), requests);
    }

    @Test void failsOnRedirectLoopsAndHttpsDowngrades() throws Exception {
        var loop = fixture(8192, chain -> redirect(chain.request(), "/start"));
        assertEquals(UPSTREAM, assertThrows(WebException.class, () -> loop.fetchPage("https://docs.example/start", 40)).reason());
        var downgrade = fixture(8192, chain -> redirect(chain.request(), "http://docs.example/page"));
        assertEquals(DENIED, assertThrows(WebException.class, () -> downgrade.fetchPage("https://docs.example/start", 40)).reason());
    }

    @Test void limitsBodyBytesBeforeParsingAndRejectsUnsupportedMedia() throws Exception {
        var oversized = fixture(10, chain -> response(chain.request(), "text/plain", "0123456789tail"));
        var clipped = oversized.fetchPage("https://docs.example/big", 100);
        assertEquals("0123456789", clipped.text());
        assertTrue(clipped.truncated());
        var binary = fixture(100, chain -> response(chain.request(), "application/octet-stream", "a file"));
        assertEquals(UPSTREAM, assertThrows(WebException.class, () -> binary.fetchPage("https://docs.example/file", 100)).reason());
    }

    @Test void propagatesTimeoutAndReportsPagesWithoutReadableText() throws Exception {
        var slow = fixture(100, chain -> { throw new SocketTimeoutException(); });
        assertEquals(TIMEOUT, assertThrows(WebException.class, () -> slow.fetchPage("https://docs.example/slow", 100)).reason());
        var empty = fixture(100, chain -> response(chain.request(), "text/html", "<script>empty</script><div id=app></div>"));
        assertEquals(UPSTREAM, assertThrows(WebException.class, () -> empty.fetchPage("https://docs.example/empty", 100)).reason());
    }

    static WebTransport transport(okhttp3.Interceptor fixture) throws Exception {
        InetAddress publicIp = NetworkPolicyTest.publicIp();
        InetAddress privateIp = InetAddress.getLoopbackAddress();
        var policy = new NetworkPolicy(List.of(), List.of(), host -> List.of(host.equals("private.example") ? privateIp : publicIp),
                System::nanoTime, Duration.ofMinutes(1), 30);
        return new WebTransport(policy, new OkHttpClient.Builder().addInterceptor(fixture).build());
    }

    static Response response(Request request, String type, String content) {
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(ResponseBody.create(content, MediaType.get(type))).build();
    }

    private static WebFetcher fixture(int maxBytes, okhttp3.Interceptor fixture) throws Exception {
        return new WebFetcher(transport(fixture), maxBytes);
    }

    private static Response redirect(Request request, String location) {
        return response(request, "text/plain", "").newBuilder().code(302).header("Location", location).build();
    }
}
