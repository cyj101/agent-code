package cn.edu.sit.agent.memory;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class LongTermMemoryTest {
    @TempDir Path directory;
    private LongTermMemory store() throws IOException { return new LongTermMemory(new StoragePaths(directory)); }
    @Test void persistsReloadsDeduplicatesAndReportsConflictWithoutOverwriting() throws Exception {
        var store = store();
        assertEquals(LongTermMemory.Status.STORED, store.save(MemoryEntry.fact("JDK 是 17", "project", "A", false)).status());
        assertEquals(LongTermMemory.Status.DUPLICATE, store.save(MemoryEntry.fact("jdk 是17", "project", "A", false)).status());
        assertEquals(LongTermMemory.Status.POSSIBLE_CONFLICT, store.save(MemoryEntry.fact("JDK 是 21", "project", "A", false)).status());
        assertEquals("JDK 是 17", store().all("A").get(0).content());
        assertTrue(Files.exists(directory.resolve("memory/long_term_memory.json.lock")));
    }
    @Test void filtersProjectsButSharesGlobalFacts() throws Exception {
        var store = store();
        store.save(MemoryEntry.fact("alpha", "project", "A", false)); store.save(MemoryEntry.fact("beta", "project", "B", false));
        store.save(MemoryEntry.fact("gamma", "global", "", false));
        assertEquals(Set.of("alpha", "gamma"), new HashSet<>(store.all("A").stream().map(MemoryEntry::content).toList()));
        assertEquals(Set.of("beta", "gamma"), new HashSet<>(store.all("B").stream().map(MemoryEntry::content).toList()));
    }
    @Test void explicitSavePromotesExactCandidateAndAutomaticWritesCannotDemoteIt() throws Exception {
        var store = store();
        store.save(MemoryEntry.fact("项目使用 JDK 17", "project", "A", true));
        assertTrue(store.all("A").get(0).candidate());
        assertEquals(LongTermMemory.Status.STORED, store.save(MemoryEntry.fact("项目使用 JDK 17", "project", "A", false)).status());
        store.save(MemoryEntry.fact("项目使用 JDK 17", "project", "A", true));
        assertFalse(store.all("A").get(0).candidate());
    }
    @Test void damagedOriginalIsNeverOverwrittenAndBackupsAreUnique() throws Exception {
        var store = store(); Path file = directory.resolve("memory/long_term_memory.json"); Files.writeString(file, "broken-original");
        assertThrows(IOException.class, () -> store.save(MemoryEntry.fact("new", "project", "A", false)));
        assertThrows(IOException.class, () -> store.all("A"));
        assertEquals("broken-original", Files.readString(file));
        try (var files = Files.list(file.getParent())) {
            var backups = files.filter(p -> p.getFileName().toString().contains(".corrupt-")).toList();
            assertEquals(2, backups.size());
            for (Path backup : backups) assertEquals("broken-original", Files.readString(backup));
        }
    }
    @Test void concurrentIndependentInstancesDoNotLoseWrites() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < 60; i++) futures.add(pool.submit(() -> {
                try { assertEquals(LongTermMemory.Status.STORED, store().save(MemoryEntry.fact(UUID.randomUUID().toString(), "project", "A", false)).status()); }
                catch (IOException e) { throw new AssertionError(e); }
            }));
            for (Future<?> future : futures) future.get(10, TimeUnit.SECONDS);
            assertEquals(60, store().all("A").size());
        } finally { pool.shutdownNow(); }
    }
    @Test void realProcessesCoordinateUsingSidecarFileLock() throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        List<Process> processes = new ArrayList<>();
        try {
            for (String owner : List.of("one", "two")) processes.add(new ProcessBuilder(java, "-cp", classpath, WriterProcess.class.getName(), directory.toString(), owner)
                    .redirectErrorStream(true).redirectOutput(directory.resolve(owner + ".log").toFile()).start());
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!(Files.exists(directory.resolve("ready-one")) && Files.exists(directory.resolve("ready-two"))) && System.nanoTime() < deadline) Thread.sleep(20);
            assertTrue(Files.exists(directory.resolve("ready-one"))); assertTrue(Files.exists(directory.resolve("ready-two")));
            Files.writeString(directory.resolve("start"), "go");
            for (Process process : processes) { assertTrue(process.waitFor(15, TimeUnit.SECONDS)); assertEquals(0, process.exitValue()); }
            assertEquals(40, store().all("A").size());
        } finally { for (Process process : processes) if (process.isAlive()) process.destroyForcibly(); }
    }
    public static class WriterProcess {
        public static void main(String[] args) throws Exception {
            Path root = Path.of(args[0]); var memory = new LongTermMemory(new StoragePaths(root));
            Files.writeString(root.resolve("ready-" + args[1]), "ready");
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
            while (!Files.exists(root.resolve("start"))) { if (System.nanoTime() > deadline) throw new IOException("barrier timeout"); Thread.sleep(10); }
            for (int i = 0; i < 20; i++) {
                if (memory.save(MemoryEntry.fact(UUID.randomUUID().toString(), "project", "A", false)).status() != LongTermMemory.Status.STORED) throw new IOException("not stored");
            }
        }
    }
}
