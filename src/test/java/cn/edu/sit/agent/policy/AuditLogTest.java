package cn.edu.sit.agent.policy;

import cn.edu.sit.agent.util.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

class AuditLogTest {
    @TempDir Path data;

    @Test
    void concurrentWritersKeepWholeRecordsAcrossInstances() throws Exception {
        var clock = fixed("2026-12-01T12:00:00Z");
        ExecutorService pool = Executors.newFixedThreadPool(5);
        try {
            var tasks = new ArrayList<Future<?>>();
            for (int i = 0; i < 40; i++) {
                String id = "call-" + i;
                tasks.add(pool.submit(() -> {
                    append(new AuditLog(data, clock), id);
                    return null;
                }));
            }
            for (var task : tasks) task.get(6, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        var rows = new AuditLog(data, clock).recent(60);
        assertEquals(40, rows.size());
        assertEquals(40, rows.stream().map(AuditLog.Entry::callId).distinct().count());
        var lines = Files.readAllLines(data.resolve("audit/2026-12-01.jsonl"));
        assertEquals(40, lines.size());
        for (String line : lines) assertEquals("deny", Json.parse(line).path("outcome").asText());
    }

    @Test
    void readsRecentAcrossDaysAndRepairsInterruptedTailBeforeNextWrite() throws Exception {
        var older = new AuditLog(data, fixed("2026-12-01T12:00:00Z"));
        var latest = new AuditLog(data, fixed("2026-12-02T12:00:00Z"));
        assertTrue(latest.recent(2).isEmpty());
        append(older, "old");
        append(latest, "latest");
        Path currentFile = data.resolve("audit/2026-12-02.jsonl");
        Files.writeString(currentFile, "{\"timestamp\":", StandardOpenOption.APPEND);
        assertEquals(List.of("latest", "old"), latest.recent(3).stream().map(AuditLog.Entry::callId).toList());
        append(latest, "recovered");
        assertEquals(List.of("recovered", "latest", "old"),
                latest.recent(3).stream().map(AuditLog.Entry::callId).toList());
        assertThrows(IllegalArgumentException.class, () -> latest.recent(201));
    }

    private static Clock fixed(String time) { return Clock.fixed(Instant.parse(time), ZoneOffset.UTC); }

    private static void append(AuditLog audit, String id) throws Exception {
        audit.append(id, "execute_command", "HIGH", "command=echo", AuditLog.Stage.finish,
                AuditLog.Outcome.deny, AuditLog.Approver.hitl, "reject");
    }
}
