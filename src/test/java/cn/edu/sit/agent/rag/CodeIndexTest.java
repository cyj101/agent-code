package cn.edu.sit.agent.rag;

import cn.edu.sit.agent.policy.PathGuard;
import cn.edu.sit.agent.util.Json;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

class CodeIndexTest {
    @TempDir Path temporary;

    @Test
    void usesGroupOfThirtyTwoAndSkipsUnchangedByContentAcrossRuns() throws Exception {
        Path project = Files.createDirectory(temporary.resolve("project"));
        Path home = temporary.resolve("data");
        for (int i = 0; i < 35; i++) {
            Files.writeString(project.resolve("Type" + i + ".java"), "class Type" + i + " {}");
        }
        Files.writeString(project.resolve(".env"), "PRIVATE=excluded");
        var batches = Collections.synchronizedList(new java.util.ArrayList<Integer>());
        var failing = new AtomicBoolean();
        try (var server = new MockWebServer()) {
            server.setDispatcher(new Dispatcher() {
                @Override public MockResponse dispatch(RecordedRequest request) {
                    if (failing.get()) return new MockResponse().setResponseCode(500);
                    var inputs = Json.parseUnchecked(request.getBody().readUtf8()).path("input");
                    assertFalse(inputs.toString().contains("PRIVATE"));
                    batches.add(inputs.size());
                    return new MockResponse().setBody("{\"embeddings\":["
                            + String.join(",", Collections.nCopies(inputs.size(), "[1,2]")) + "]}");
                }
            });
            var embedding = new EmbeddingClient("ollama", "primary", server.url("/").toString(), null);
            var index = new CodeIndex(new PathGuard(project), home, embedding);
            var initial = index.index();
            assertEquals(35, initial.updated());
            assertEquals(List.of(32, 3), batches);
            assertEquals(35, initial.chunks());
            var changed = project.resolve("Type0.java");
            FileTime lastModified = Files.getLastModifiedTime(changed);
            Files.setLastModifiedTime(changed, FileTime.fromMillis(lastModified.toMillis() - 10000));
            assertEquals(35, new CodeIndex(new PathGuard(project), home, embedding).index().unchanged());
            assertEquals(List.of(32, 3), batches);

            Files.writeString(changed, "class Replaced {}");
            Files.setLastModifiedTime(changed, lastModified);
            failing.set(true);
            var failed = index.index();
            assertEquals(1, failed.failed());
            assertEquals(35, failed.chunks());
            try (var store = index.openExisting()) {
                var names = new java.util.ArrayList<String>();
                store.forEachChunk((chunk, vector) -> names.add(chunk.name()));
                assertTrue(names.contains("Type0"));
                assertFalse(names.contains("Replaced"));
            }
            failing.set(false);
            Files.delete(project.resolve("Type1.java"));
            var retry = index.index();
            assertEquals(1, retry.updated());
            assertEquals(1, retry.removed());
            assertEquals(33, retry.unchanged());
            assertEquals(34, retry.chunks());
            assertEquals(List.of(32, 3, 1), batches);

            var switched = new CodeIndex(new PathGuard(project), home,
                    new EmbeddingClient("ollama", "another", server.url("/").toString(), null));
            assertNull(switched.openExisting());
            var otherProject = Files.createDirectory(temporary.resolve("other"));
            assertNull(new CodeIndex(new PathGuard(otherProject), home, embedding).openExisting());
        }
    }
}
