package cn.edu.sit.agent.runtime;

import org.junit.jupiter.api.Test;

import java.io.InterruptedIOException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CancellationContextTest {
    @Test
    void callbacksRunOnceIncludingLateRegistrationAndRemovedCallbacksStayRemoved() {
        CancellationToken token = new CancellationToken();
        AtomicInteger callbacks = new AtomicInteger();
        CancellationToken.Registration removed = token.onCancel(() -> callbacks.addAndGet(100));
        removed.close();
        token.onCancel(() -> { throw new IllegalStateException(); });
        token.onCancel(callbacks::incrementAndGet);
        token.cancel();
        token.cancel();
        token.onCancel(callbacks::incrementAndGet).close();
        assertEquals(2, callbacks.get());
        assertTrue(token.isCancelled());
    }

    @Test
    void nestedScopesRestorePreviousBindingEvenWhenCancelled() {
        CancellationToken outer = new CancellationToken();
        CancellationToken inner = new CancellationToken();
        try (CancellationContext.Scope ignored = CancellationContext.bind(outer)) {
            try (CancellationContext.Scope nested = CancellationContext.bind(inner)) {
                inner.cancel();
                assertThrows(InterruptedIOException.class, CancellationContext::throwIfCancelled);
            }
            assertSame(outer, CancellationContext.current());
            assertFalse(CancellationContext.isCancelled());
        }
        assertNull(CancellationContext.current());
    }

    @Test
    void independentThreadDoesNotInheritAnotherRunsToken() throws Exception {
        var executor = Executors.newSingleThreadExecutor();
        CancellationToken first = new CancellationToken();
        try (CancellationContext.Scope ignored = CancellationContext.bind(first)) {
            first.cancel();
            assertTrue(executor.submit(() -> {
                assertNull(CancellationContext.current());
                CancellationToken second = new CancellationToken();
                try (CancellationContext.Scope binding = CancellationContext.bind(second)) {
                    return !CancellationContext.isCancelled();
                }
            }).get(2, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void interruptedThreadIsCancelledWithoutClearingFlag() {
        Thread.currentThread().interrupt();
        try {
            assertTrue(new CancellationToken().isCancelled());
            assertThrows(InterruptedIOException.class, CancellationContext::throwIfCancelled);
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void childScopeKeepsApprovalIdentityAndDoesNotCancelParentOnLocalTimeout() {
        var task = new CancellationToken();
        var child = new CancellationToken();
        var paused = new AtomicInteger();
        try (var outer = CancellationContext.bind(task);
             var scope = CancellationContext.bindBatch(task, child, () -> {
                 paused.incrementAndGet();
                 return paused::decrementAndGet;
             })) {
            assertSame(task, CancellationContext.taskToken());
            assertSame(child, CancellationContext.current());
            try (var wait = CancellationContext.pauseExecutionBudget()) {
                assertEquals(1, paused.get());
            }
            assertEquals(0, paused.get());
            child.cancel();
            assertTrue(CancellationContext.isCancelled());
            assertFalse(task.isCancellationRequested());
        }
        assertNull(CancellationContext.taskToken());
    }
}
