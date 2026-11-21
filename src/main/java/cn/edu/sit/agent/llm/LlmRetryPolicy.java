package cn.edu.sit.agent.llm;

import cn.edu.sit.agent.runtime.CancellationContext;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;

/** Bounded retry timing. Delivery state is checked separately by the transport. */
final class LlmRetryPolicy {
    private final int maxAttempts;
    private final long baseDelayMillis;
    private final long maxDelayMillis;
    private final DoubleSupplier random;
    private final Sleeper sleeper;
    private final Clock clock;

    LlmRetryPolicy(int maxAttempts, long baseDelayMillis, long maxDelayMillis,
                   DoubleSupplier random, Sleeper sleeper, Clock clock) {
        if (maxAttempts < 1 || maxAttempts > 3 || baseDelayMillis < 0 || maxDelayMillis < baseDelayMillis) {
            throw new IllegalArgumentException("Invalid retry bounds");
        }
        this.maxAttempts = maxAttempts;
        this.baseDelayMillis = baseDelayMillis;
        this.maxDelayMillis = maxDelayMillis;
        this.random = Objects.requireNonNull(random);
        this.sleeper = Objects.requireNonNull(sleeper);
        this.clock = Objects.requireNonNull(clock);
    }

    static LlmRetryPolicy defaults() {
        return new LlmRetryPolicy(3, 500, 30_000,
                () -> ThreadLocalRandom.current().nextDouble(), Thread::sleep, Clock.systemUTC());
    }

    int maxAttempts() {
        return maxAttempts;
    }

    boolean isRetryable(IOException failure) {
        return LlmFailureClassifier.classify(failure) == LlmFailureClassifier.Category.TRANSIENT;
    }

    long delayMillis(int retryNumber, String retryAfter) {
        long delay = baseDelayMillis;
        for (int i = 1; i < retryNumber; i++) {
            delay = delay > maxDelayMillis / 2 ? maxDelayMillis : Math.min(maxDelayMillis, delay * 2);
        }
        double jitter = 0.8 + Math.max(0, Math.min(1, random.getAsDouble())) * 0.4;
        long jittered = Math.min(maxDelayMillis, Math.max(0, Math.round(delay * jitter)));
        return Math.min(maxDelayMillis, Math.max(jittered, retryAfterMillis(retryAfter)));
    }

    void pause(long millis) throws InterruptedIOException {
        long remaining = Math.max(0, millis);
        while (true) {
            CancellationContext.throwIfCancelled();
            if (remaining == 0) {
                return;
            }
            long slice = Math.min(100, remaining);
            try {
                sleeper.sleep(slice);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("等待 LLM 重试时被中断");
            }
            remaining -= slice;
        }
    }

    private long retryAfterMillis(String header) {
        if (header == null || header.isBlank()) {
            return 0;
        }
        try {
            long seconds = Long.parseLong(header.strip());
            return seconds <= 0 ? 0 : seconds > maxDelayMillis / 1000 ? maxDelayMillis : seconds * 1000;
        } catch (NumberFormatException ignored) {
            try {
                long millis = Duration.between(clock.instant(), ZonedDateTime.parse(header.strip(),
                        DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()).toMillis();
                return Math.max(0, Math.min(maxDelayMillis, millis));
            } catch (DateTimeParseException | ArithmeticException invalidDate) {
                return 0;
            }
        }
    }

    @FunctionalInterface
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }
}
