package cn.edu.sit.agent.llm;

import org.junit.jupiter.api.Test;

import java.io.InterruptedIOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LlmRetryPolicyTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-20T00:00:00Z"), ZoneOffset.UTC);

    @Test
    void computesExponentialBackoffWithBoundedJitter() {
        LlmRetryPolicy policy = policy(0.5);
        assertEquals(500, policy.delayMillis(1, null));
        assertEquals(1000, policy.delayMillis(2, null));
        assertEquals(30_000, policy.delayMillis(100, null));
        assertEquals(400, policy(0).delayMillis(1, null));
        assertEquals(600, policy(1).delayMillis(1, null));
    }

    @Test
    void honorsRetryAfterSecondsAndHttpDateWithCap() {
        LlmRetryPolicy policy = policy(0.5);
        assertEquals(2000, policy.delayMillis(1, "2"));
        assertEquals(3000, policy.delayMillis(1, "Fri, 20 Nov 2026 00:00:03 GMT"));
        assertEquals(30_000, policy.delayMillis(1, "9223372036854775807"));
        assertEquals(500, policy.delayMillis(1, "invalid"));
        assertEquals(500, policy.delayMillis(1, "-5"));
        assertEquals(500, policy.delayMillis(1, "Thu, 19 Nov 2026 00:00:00 GMT"));
    }

    @Test
    void injectableSleeperAvoidsRealWaits() throws InterruptedIOException {
        List<Long> waits = new ArrayList<>();
        LlmRetryPolicy policy = new LlmRetryPolicy(3, 500, 30_000, () -> 0.5, waits::add, CLOCK);

        policy.pause(policy.delayMillis(1, null));
        policy.pause(policy.delayMillis(2, null));

        assertEquals(1500L, waits.stream().mapToLong(Long::longValue).sum());
        assertTrue(waits.stream().allMatch(wait -> wait <= 100));
        assertEquals(3, policy.maxAttempts());
    }

    @Test
    void interruptedSleepRestoresFlagAndStopsRetrying() {
        LlmRetryPolicy policy = new LlmRetryPolicy(3, 500, 30_000, () -> 0.5,
                millis -> { throw new InterruptedException(); }, CLOCK);
        try {
            assertThrows(InterruptedIOException.class, () -> policy.pause(500));
            assertTrue(Thread.currentThread().isInterrupted());
            assertFalse(policy.isRetryable(LlmException.http(503, null)));
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void rejectsAttemptLimitsThatWouldExceedContract() {
        assertThrows(IllegalArgumentException.class,
                () -> new LlmRetryPolicy(4, 0, 0, () -> 0.5, millis -> { }, CLOCK));
    }

    @Test
    void tokenCancellationStopsRetryDelayAtNextSlice() {
        var token = new cn.edu.sit.agent.runtime.CancellationToken();
        List<Long> waits = new ArrayList<>();
        LlmRetryPolicy policy = new LlmRetryPolicy(3, 500, 30_000, () -> 0.5, millis -> {
            waits.add(millis);
            token.cancel();
        }, CLOCK);
        try (var ignored = cn.edu.sit.agent.runtime.CancellationContext.bind(token)) {
            assertThrows(InterruptedIOException.class, () -> policy.pause(30_000));
        }
        assertEquals(List.of(100L), waits);
    }

    private LlmRetryPolicy policy(double jitter) {
        return new LlmRetryPolicy(3, 500, 30_000, () -> jitter, millis -> { }, CLOCK);
    }
}
