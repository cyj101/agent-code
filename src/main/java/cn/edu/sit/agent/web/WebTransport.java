package cn.edu.sit.agent.web;

import cn.edu.sit.agent.runtime.CancellationContext;
import okhttp3.ConnectionPool;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.Proxy;
import java.net.UnknownHostException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static cn.edu.sit.agent.web.WebException.Reason.*;

/**
 * Each hop connects directly to its own validated addresses and has no ambient credentials.
 */
final class WebTransport
{
    private static final OkHttpClient BASE = new OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build();
    private final NetworkPolicy policy;
    private final OkHttpClient http;

    WebTransport(NetworkPolicy policy)
    {
        this(policy, BASE);
    }

    WebTransport(NetworkPolicy policy, OkHttpClient base)
    {
        this.policy = policy;
        this.http = base.newBuilder().proxy(Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
                .retryOnConnectionFailure(false).cookieJar(okhttp3.CookieJar.NO_COOKIES)
                .authenticator(okhttp3.Authenticator.NONE).proxyAuthenticator(okhttp3.Authenticator.NONE)
                .cache(null).build();
    }

    static long deadline()
    {
        return System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
    }

    <T> T request(Request request, long deadline, boolean applyFetchRules, ResponseReader<T> reader) throws IOException
    {
        var target = policy.resolve(NetworkPolicy.httpUrl(request.url().toString()), deadline, applyFetchRules);
        var pool = new ConnectionPool(0, 1, TimeUnit.SECONDS);
        var sent = new AtomicBoolean();
        long remaining = NetworkPolicy.remaining(deadline);
        // Isolate the connection pool so a new DNS decision is respected on every redirect hop.
        var call = http.newBuilder().connectionPool(pool).dns(host ->
        {
            if (!host.equals(target.url().host())) throw new UnknownHostException("未校验的网页主机。");
            return target.addresses();
        }).addNetworkInterceptor(chain ->
        {
            var connection = chain.connection();
            if (connection == null || !target.addresses().contains(connection.route().socketAddress().getAddress()))
                throw new WebException(DENIED, "网页连接未使用已校验的地址。");
            if (!sent.compareAndSet(false, true)) throw new WebException(UPSTREAM, "网页请求已尝试，未自动重发。");
            return chain.proceed(chain.request());
        }).callTimeout(remaining, TimeUnit.NANOSECONDS).build().newCall(request.newBuilder().url(target.url()).build());
        try (var cancel = CancellationContext.onCancel(call::cancel))
        {
            CancellationContext.throwIfCancelled();
            try (var response = call.execute())
            {
                T result = reader.read(response);
                CancellationContext.throwIfCancelled();
                NetworkPolicy.remaining(deadline);
                return result;
            }
        } catch (WebException failure)
        {
            throw failure;
        } catch (InterruptedIOException timeout)
        {
            CancellationContext.throwIfCancelled();
            throw new WebException(TIMEOUT, "网页请求超时。");
        } catch (IOException failed)
        {
            CancellationContext.throwIfCancelled();
            throw new WebException(UPSTREAM, "网页请求失败，请检查网络或服务状态。");
        } finally
        {
            pool.evictAll();
        }
    }

    @FunctionalInterface
    interface ResponseReader<T>
    {
        T read(Response response) throws IOException;
    }
}
