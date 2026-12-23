package cn.edu.sit.agent.web;

import cn.edu.sit.agent.runtime.CancellationContext;
import cn.edu.sit.agent.runtime.CancellationToken;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.InterruptedIOException;
import java.net.InetAddress;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static cn.edu.sit.agent.web.WebException.Reason.*;
import static org.junit.jupiter.api.Assertions.*;

class NetworkPolicyTest {
    @ParameterizedTest
    @ValueSource(strings = {"http://127.0.0.1", "http://10.0.0.1", "http://172.16.0.1", "http://192.168.1.1",
            "http://169.254.169.254", "http://100.64.0.1", "http://[::1]", "http://[fc00::1]", "http://[fe80::1]"})
    void rejectsNonPublicAddressesBeforeConnection(String url) {
        var policy = new NetworkPolicy(List.of(), List.of(), host -> List.of(InetAddress.getByName(host)),
                System::nanoTime, Duration.ofMinutes(1), 30);
        var error = assertThrows(WebException.class,
                () -> policy.resolve(NetworkPolicy.httpUrl(url), WebTransport.deadline(), true));
        assertEquals(DENIED, error.reason());
    }

    @ParameterizedTest
    @ValueSource(strings = {"file:///tmp/data", "https://user:password@example.org/", "https://@example.org/",
            "https://example.org:8080/", "https:///example.org/", "http://example.org/path with space"})
    void rejectsDisallowedUrlForms(String url) {
        assertThrows(WebException.class, () -> NetworkPolicy.httpUrl(url));
    }

    @Test void checkingAllDnsAnswersRejectsMixedDestinations() throws Exception {
        InetAddress publicIp = publicIp();
        InetAddress loopback = InetAddress.getLoopbackAddress();
        var policy = new NetworkPolicy(List.of(), List.of(), host -> List.of(publicIp, loopback),
                System::nanoTime, Duration.ofMinutes(1), 30);
        var error = assertThrows(WebException.class, () -> policy.resolve(NetworkPolicy.httpUrl("https://mixed.example/"),
                WebTransport.deadline(), true));
        assertEquals(DENIED, error.reason());
    }

    @Test void canonicalHostRulesCheckLabelBoundariesAndDenyHasPriority() throws Exception {
        InetAddress resolved = publicIp();
        var lookups = new AtomicInteger();
        var policy = new NetworkPolicy(List.of("Example.org."), List.of("blocked.example.org"), host -> {
            lookups.incrementAndGet();
            return List.of(resolved);
        }, System::nanoTime, Duration.ofMinutes(1), 30);
        var target = policy.resolve(NetworkPolicy.httpUrl("https://Docs.Example.org./index#part"), WebTransport.deadline(), true);
        assertEquals("https://docs.example.org/index", target.url().toString());
        assertEquals(List.of(resolved), target.addresses());
        for (String host : List.of("blocked.example.org", "notexample.org", "example.org.other.org")) {
            var error = assertThrows(WebException.class, () -> policy.resolve(NetworkPolicy.httpUrl("https://" + host),
                    WebTransport.deadline(), true));
            assertEquals(DENIED, error.reason());
        }
        assertEquals(1, lookups.get());
    }

    @Test void rateLimitUsesARollingWindow() throws Exception {
        var clock = new AtomicLong();
        var policy = new NetworkPolicy(List.of(), List.of(), host -> List.of(), clock::get, Duration.ofNanos(100), 2);
        policy.acquire();
        clock.set(50);
        policy.acquire();
        clock.set(99);
        assertEquals(RATE_LIMIT, assertThrows(WebException.class, policy::acquire).reason());
        clock.set(100);
        policy.acquire();
        assertEquals(RATE_LIMIT, assertThrows(WebException.class, policy::acquire).reason());
        clock.set(150);
        policy.acquire();
    }

    @Test void cancellingTaskStopsTheWaitForDns() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var cancelled = new CancellationToken();
        var requests = Executors.newSingleThreadExecutor();
        var policy = new NetworkPolicy(List.of(), List.of(), host -> {
            started.countDown();
            try { release.await(5, TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            return List.of();
        }, System::nanoTime, Duration.ofMinutes(1), 30);
        try {
            var result = requests.submit(() -> {
                try (var scope = CancellationContext.bind(cancelled)) {
                    return assertThrows(InterruptedIOException.class, () -> policy.resolve(
                            NetworkPolicy.httpUrl("https://slow.example/"), WebTransport.deadline(), true));
                }
            });
            assertTrue(started.await(3, TimeUnit.SECONDS));
            cancelled.cancel();
            assertNotNull(result.get(3, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            requests.shutdownNow();
        }
    }

    static InetAddress publicIp() throws java.net.UnknownHostException {
        return InetAddress.getByAddress(new byte[]{8, 8, 8, 8});
    }
}
