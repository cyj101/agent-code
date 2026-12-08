package cn.edu.sit.agent.rag;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class VectorStoreTest {
    @TempDir Path temporary;

    @Test
    void replacementAndRemovalUpdateAllThreeTables() throws Exception {
        Path database = temporary.resolve("index.db");
        try (var store = new VectorStore(database)) {
            store.replaceFiles(List.of(file("A.java", "first", "A", new float[]{1, 2})), List.of());
            assertEquals("first", store.indexedFiles().get("A.java"));
            assertEquals(new VectorStore.Stats(1, 1, 1), store.stats());
            assertEquals("A.run()", store.relations("A.run", 5).get(0).toName());
            store.replaceFiles(List.of(file("A.java", "second", "Replacement", new float[]{2, 1})), List.of());
            assertEquals(new VectorStore.Stats(1, 1, 1), store.stats());
            assertTrue(store.relations("A", 5).isEmpty());
        }
        try (var store = new VectorStore(database, true)) {
            var chunks = new ArrayList<CodeChunk>();
            store.forEachChunk((chunk, vector) -> {
                chunks.add(chunk);
                assertArrayEquals(new float[]{2, 1}, vector);
            });
            assertEquals("Replacement.run()", chunks.get(0).name());
            assertEquals("second", store.indexedFiles().get("A.java"));
        }
        try (var store = new VectorStore(database)) {
            store.replaceFiles(List.of(), List.of("A.java"));
            assertEquals(new VectorStore.Stats(0, 0, 0), store.stats());
        }
    }

    @Test
    void rollsBackPreviouslyWrittenRowsAndRemovalsWhenOneVectorIsInvalid() throws Exception {
        try (var store = new VectorStore(temporary.resolve("rollback.db"))) {
            store.replaceFiles(List.of(file("A.java", "old", "A", new float[]{1, 2}),
                    file("Remove.java", "old", "Remove", new float[]{2, 3})), List.of());

            assertThrows(SQLException.class, () -> store.replaceFiles(
                    List.of(file("A.java", "new", "Changed", new float[]{1, 2}),
                            file("B.java", "new", "B", new float[]{1})),
                    List.of("Remove.java")));

            assertEquals("old", store.indexedFiles().get("A.java"));
            assertEquals("old", store.indexedFiles().get("Remove.java"));
            assertFalse(store.indexedFiles().containsKey("B.java"));
            assertEquals(new VectorStore.Stats(2, 2, 2), store.stats());
            assertEquals(1, store.relations("A", 5).size());
            assertTrue(store.relations("Changed", 5).isEmpty());
        }
    }

    private static VectorStore.FileIndex file(String path, String hash, String type, float[] vector) {
        CodeChunk chunk = new CodeChunk(path, "method", type + ".run()", 2, 3, "void run() {}");
        return new VectorStore.FileIndex(path, hash, List.of(new VectorStore.Entry(chunk, vector)),
                List.of(new CodeRelation(path, type, path, type + ".run()", "contains")));
    }
}
