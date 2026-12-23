package cn.edu.sit.agent.web;

import cn.edu.sit.agent.config.ConfigException;
import cn.edu.sit.agent.runtime.CancellationContext;
import okhttp3.Dns;
import okhttp3.HttpUrl;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.InetAddress;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.*;
import java.util.function.LongSupplier;

import static cn.edu.sit.agent.web.WebException.Reason.*;

/**
 * Validates a target once per request and carries that exact address set to the HTTP transport.
 */
public final class NetworkPolicy
{
    static final int MAX_URL_CHARS = 4096;
    private static final ThreadPoolExecutor RESOLVERS = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(16), task ->
    {
        Thread thread = new Thread(task, "agent-web-dns");
        thread.setDaemon(true);
        return thread;
    });

    static
    {
        RESOLVERS.allowCoreThreadTimeOut(true);
    }

    private final List<String> allowed;
    private final List<String> denied;
    private final Dns dns;
    private final LongSupplier clock;
    private final long windowNanos;
    private final int requestsPerWindow;
    private final ArrayDeque<Long> requests = new ArrayDeque<>();

    public NetworkPolicy(List<String> allowed, List<String> denied)
    {
        this(allowed, denied, Dns.SYSTEM, System::nanoTime, Duration.ofMinutes(1), 30);
    }

    NetworkPolicy(List<String> allowed, List<String> denied, Dns dns, LongSupplier clock, Duration window, int limit)
    {
        this.allowed = allowed.stream().map(NetworkPolicy::hostRule).toList();
        this.denied = denied.stream().map(NetworkPolicy::hostRule).toList();
        this.dns = dns;
        this.clock = clock;
        if (window.isNegative() || window.isZero() || limit < 1)
            throw new IllegalArgumentException("网络限流配置无效。");
        this.windowNanos = window.toNanos();
        this.requestsPerWindow = limit;
    }

    static HttpUrl httpUrl(String value) throws WebException
    {
        String text = value == null ? "" : value.strip();
        String lower = text.toLowerCase(Locale.ROOT);
        if (text.length() > MAX_URL_CHARS || !(lower.startsWith("https://") || lower.startsWith("http://"))
                || text.chars().anyMatch(ch -> ch <= 32 || ch == 127 || ch == '\\'))
            throw new WebException(INVALID_INPUT, "请输入有效的 HTTP 或 HTTPS URL。");
        int start = text.indexOf("://") + 3;
        if (start == text.length() || "/?#".indexOf(text.charAt(start)) >= 0)
            throw new WebException(INVALID_INPUT, "URL 缺少主机名。");
        int end = start;
        while (end < text.length() && "/?#".indexOf(text.charAt(end)) < 0) end++;
        HttpUrl url = HttpUrl.parse(text);
        if (url == null || text.substring(start, end).contains("@") || url.uri().getRawUserInfo() != null)
            throw new WebException(INVALID_INPUT, "URL 无效或含有用户凭据。");
        if (url.port() != HttpUrl.defaultPort(url.scheme()))
            throw new WebException(DENIED, "网页请求仅允许 HTTP 和 HTTPS 的默认端口。");
        String host = normalizeHost(url.host());
        if (host.isBlank() || host.endsWith(".") || host.contains(".."))
            throw new WebException(INVALID_INPUT, "URL 主机名无效。");
        return url.newBuilder().host(host).fragment(null).build();
    }

    ResolvedTarget resolve(HttpUrl url, long deadline, boolean applyFetchRules) throws IOException
    {
        CancellationContext.throwIfCancelled();
        String host = url.host();
        if (under(host, "localhost") || under(host, "local") || under(host, "internal") || under(host, "home.arpa"))
            throw new WebException(DENIED, "禁止访问本地或内网主机。");
        if (applyFetchRules && (denied.stream().anyMatch(domain -> under(host, domain))
                || !allowed.isEmpty() && allowed.stream().noneMatch(domain -> under(host, domain))))
            throw new WebException(DENIED, "目标域名不符合网页访问策略。");
        acquire();
        List<InetAddress> addresses = lookup(host, deadline);
        if (addresses.isEmpty()) throw new WebException(UPSTREAM, "网页主机无法解析。");
        if (addresses.stream().anyMatch(address -> !publicAddress(address)))
            throw new WebException(DENIED, "目标包含非公网地址，已拒绝连接。");
        return new ResolvedTarget(url, addresses);
    }

    private List<InetAddress> lookup(String host, long deadline) throws IOException
    {
        var future = new FutureTask<>(() -> List.copyOf(dns.lookup(host)));
        try (var cancel = CancellationContext.onCancel(() -> future.cancel(true)))
        {
            remaining(deadline);
            RESOLVERS.execute(future);
            return future.get(remaining(deadline), TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted)
        {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("网页请求已取消。");
        } catch (CancellationException cancelled)
        {
            throw new InterruptedIOException("网页请求已取消。");
        } catch (TimeoutException timeout)
        {
            throw new WebException(TIMEOUT, "网页域名解析超时。");
        } catch (RejectedExecutionException busy)
        {
            throw new WebException(RATE_LIMIT, "网页域名解析繁忙，请稍后再试。");
        } catch (ExecutionException failed)
        {
            throw new WebException(UPSTREAM, "网页主机无法解析。");
        } finally
        {
            future.cancel(true);
            RESOLVERS.remove(future);
        }
    }

    synchronized void acquire() throws WebException
    {
        long now = clock.getAsLong();
        while (!requests.isEmpty() && now - requests.getFirst() >= windowNanos) requests.removeFirst();
        if (requests.size() >= requestsPerWindow) throw new WebException(RATE_LIMIT, "网页请求过于频繁，请稍后再试。");
        requests.addLast(now);
    }

    static long remaining(long deadline) throws WebException
    {
        long remaining = deadline - System.nanoTime();
        if (remaining < TimeUnit.MILLISECONDS.toNanos(1)) throw new WebException(TIMEOUT, "网页请求超时。");
        return remaining;
    }

    private static boolean publicAddress(InetAddress address)
    {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) return false;
        if (address instanceof java.net.Inet6Address ipv6 && ipv6.getScopeId() != 0) return false;
        byte[] ip = address.getAddress();
        int first = ip[0] & 255, second = ip[1] & 255, third = ip[2] & 255;
        if (ip.length == 4)
        {
            return first != 0 && first < 224 && !(first == 100 && second >= 64 && second <= 127)
                    && !(first == 192 && (second == 0 && (third == 0 || third == 2) || second == 88 && third == 99))
                    && !(first == 198 && (second == 18 || second == 19 || second == 51 && third == 100))
                    && !(first == 203 && second == 0 && third == 113);
        }
        return (first & 0xe0) == 0x20 && !(first == 0x20 && second == 2)
                && !(first == 0x20 && second == 1 && (third <= 1 || third == 0x0d && (ip[3] & 255) == 0xb8))
                && !(first == 0x3f && second == 0xff);
    }

    private static String hostRule(String text)
    {
        try
        {
            String host = normalizeHost(new HttpUrl.Builder().scheme("https").host(text.strip()).build().host());
            if (host.contains("*") || host.isBlank()) throw new IllegalArgumentException();
            return host;
        } catch (IllegalArgumentException invalid)
        {
            throw new ConfigException("网页域名规则无效，请填写逗号分隔的主机名。");
        }
    }

    private static String normalizeHost(String host)
    {
        return host.endsWith(".") ? host.substring(0, host.length() - 1) : host;
    }

    private static boolean under(String host, String domain)
    {
        return host.equals(domain) || host.endsWith("." + domain);
    }

    record ResolvedTarget(HttpUrl url, List<InetAddress> addresses)
    {
    }
}
