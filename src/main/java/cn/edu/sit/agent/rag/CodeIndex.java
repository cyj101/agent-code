package cn.edu.sit.agent.rag;

import cn.edu.sit.agent.memory.StoragePaths;
import cn.edu.sit.agent.policy.PathGuard;
import cn.edu.sit.agent.policy.PolicyException;
import cn.edu.sit.agent.runtime.CancellationContext;
import cn.edu.sit.agent.util.CodeFiles;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.*;

public final class CodeIndex {
    private static final int PARSERS = Math.min(4, Runtime.getRuntime().availableProcessors());
    private static final String INDEX_VERSION = "phase-06-v1";
    private final PathGuard guard;
    private final Path dataRoot;
    private final EmbeddingClient embedding;
    private final String databaseName;
    private final CodeChunker chunker = new CodeChunker();
    private final CodeAnalyzer analyzer = new CodeAnalyzer();

    public CodeIndex(PathGuard guard, Path dataRoot, EmbeddingClient embedding) {
        this.guard = guard;
        this.dataRoot = dataRoot.toAbsolutePath().normalize();
        this.embedding = embedding;
        String project = sha256(guard.root().toString().getBytes(StandardCharsets.UTF_8));
        String configuration = sha256((INDEX_VERSION + "\n" + embedding.identity()).getBytes(StandardCharsets.UTF_8));
        databaseName = "rag/" + project + "-" + configuration + ".db";
    }

    public Report index() throws IOException, SQLException, InterruptedException {
        CancellationContext.throwIfCancelled();
        StoragePaths paths = new StoragePaths(dataRoot);
        paths.directory("rag");
        Path database = checkedStoragePath(paths, databaseName);
        Path lockFile = checkedStoragePath(paths, databaseName + ".lock");
        try (var channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                     LinkOption.NOFOLLOW_LINKS);
             var lock = lock(channel);
             var store = new VectorStore(database)) {
            return scan(store, database.getParent());
        }
    }

    private Report scan(VectorStore store, Path indexDirectory) throws IOException, SQLException, InterruptedException {
        Pipeline pipeline = new Pipeline(store);
        try {
            int unreadable = CodeFiles.walk(guard, guard.root(), (file, attrs) -> {
                if (file.startsWith(indexDirectory)) return true;
                pipeline.submit(file, attrs.size());
                return true;
            });
            pipeline.finish();
            List<String> removed = new ArrayList<>();
            if (unreadable == 0) {
                for (String path : pipeline.previous.keySet()) {
                    CancellationContext.throwIfCancelled();
                    if (!pipeline.seen.contains(path) && confirmedMissing(path)) removed.add(path);
                }
            }
            if (!removed.isEmpty()) store.replaceFiles(List.of(), removed);
            var stats = store.stats();
            return new Report(pipeline.scanned, pipeline.parsedJava, pipeline.updated, pipeline.unchanged,
                    pipeline.skipped, pipeline.failed + unreadable, removed.size(), stats.chunks(), stats.relations(),
                    List.copyOf(pipeline.errors));
        } catch (ScanFailure failure) {
            if (failure.getCause() instanceof InterruptedException interruption) throw interruption;
            if (failure.getCause() instanceof SQLException databaseFailure) throw databaseFailure;
            throw failure;
        } finally {
            pipeline.workers.shutdownNow();
        }
    }

    VectorStore openExisting() throws IOException, SQLException {
        if (Files.notExists(dataRoot)) return null;
        var paths = new StoragePaths(dataRoot);
        Path database = checkedStoragePath(paths, databaseName);
        if (Files.notExists(database, LinkOption.NOFOLLOW_LINKS)) return null;
        if (!Files.isRegularFile(database, LinkOption.NOFOLLOW_LINKS)) throw new IOException("代码索引路径不是普通文件");
        return new VectorStore(database, true);
    }

    EmbeddingClient embedding() { return embedding; }

    Path projectRoot() { return guard.root(); }

    boolean isCurrentSource(String relative) {
        try {
            Path file = guard.resolveSafe(relative);
            if (!CodeFiles.relative(guard, file).equals(relative)) return false;
            var attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return attributes.isRegularFile() && attributes.size() <= CodeFiles.MAX_BYTES;
        } catch (IOException | PolicyException badPath) {
            return false;
        }
    }

    private Parsed parse(Path file, String relative, String previousHash) {
        try {
            var text = CodeFiles.readText(guard, file);
            if (text.isEmpty()) return new Parsed(relative, null, Status.SKIPPED, List.of(), List.of(), false);
            String hash = sha256(text.get().bytes());
            if (hash.equals(previousHash)) return new Parsed(relative, hash, Status.UNCHANGED, List.of(), List.of(), false);
            String source = text.get().content();
            if (source.startsWith("\uFEFF")) source = source.substring(1);
            var ast = relative.endsWith(".java") ? JavaSourceParser.parse(source)
                    : Optional.<com.github.javaparser.ast.CompilationUnit>empty();
            return new Parsed(relative, hash, Status.READY, chunker.chunk(relative, source, ast),
                    analyzer.analyze(relative, ast), ast.isPresent());
        } catch (IOException | RuntimeException failure) {
            return new Parsed(relative, null, Status.FAILED, List.of(), List.of(), false);
        }
    }

    private boolean confirmedMissing(String relative) {
        try {
            Files.readAttributes(guard.resolveSafe(relative), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return false;
        } catch (NoSuchFileException deleted) {
            return true;
        } catch (IOException | PolicyException uncertain) {
            return false;
        }
    }

    private static Path checkedStoragePath(StoragePaths paths, String relative) throws IOException {
        // Resolve both the database and SQLite's possible sidecars before opening them.
        Path file = paths.resolve(relative);
        for (String suffix : List.of("-journal", "-wal", "-shm")) {
            Path sidecar = paths.resolve(relative + suffix);
            if (!sidecar.equals(file.resolveSibling(file.getFileName() + suffix))) {
                throw new IOException("代码索引的 SQLite 辅助路径异常");
            }
        }
        if (!file.getFileName().toString().equals(Path.of(relative).getFileName().toString())) {
            throw new IOException("代码索引路径异常");
        }
        return file;
    }

    private static FileLock lock(FileChannel channel) throws IOException {
        try {
            FileLock lock = channel.tryLock();
            if (lock != null) return lock;
        } catch (OverlappingFileLockException busy) {
            // A different thread in this JVM holds the same index lock.
        }
        throw new IOException("该代码索引正在更新");
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private enum Status { READY, SKIPPED, UNCHANGED, FAILED }
    private record Parsed(String path, String hash, Status status, List<CodeChunk> chunks,
                          List<CodeRelation> relations, boolean parsedJava) { }

    public record Report(int scanned, int parsedJava, int updated, int unchanged, int skipped,
                         int failed, int removed, int chunks, int relations, List<String> errors) { }

    private static final class ScanFailure extends IOException {
        ScanFailure(Exception cause) { super(cause); }
    }

    private final class Pipeline {
        private final VectorStore store;
        private final Map<String, String> previous;
        private final Set<String> seen = new HashSet<>();
        private final ExecutorService workers = Executors.newFixedThreadPool(PARSERS);
        private final Deque<Future<Parsed>> active = new ArrayDeque<>();
        private final List<Parsed> pending = new ArrayList<>();
        private final List<String> errors = new ArrayList<>();
        private int pendingChunks;
        private int scanned;
        private int parsedJava;
        private int updated;
        private int unchanged;
        private int skipped;
        private int failed;

        Pipeline(VectorStore store) throws SQLException {
            this.store = store;
            previous = store.indexedFiles();
        }

        void submit(Path file, long size) throws IOException {
            String path = CodeFiles.relative(guard, file);
            seen.add(path);
            scanned++;
            if (size > CodeFiles.MAX_BYTES) {
                skipped++;
                return;
            }
            active.addLast(workers.submit(() -> parse(file, path, previous.get(path))));
            if (active.size() < PARSERS * 2) return;
            try {
                collect();
            } catch (InterruptedException | SQLException failure) {
                throw new ScanFailure(failure);
            }
        }

        void finish() throws IOException, SQLException, InterruptedException {
            while (!active.isEmpty()) collect();
            flush();
        }

        private void collect() throws IOException, SQLException, InterruptedException {
            var next = active.removeFirst();
            Parsed parsed;
            while (true) {
                CancellationContext.throwIfCancelled();
                try {
                    parsed = next.get(100, TimeUnit.MILLISECONDS);
                    break;
                } catch (TimeoutException waiting) {
                    // Recheck the caller's cancellation token.
                } catch (ExecutionException failure) {
                    throw new IOException("代码解析线程异常", failure.getCause());
                }
            }
            switch (parsed.status()) {
                case SKIPPED -> skipped++;
                case UNCHANGED -> unchanged++;
                case FAILED -> {
                    failed++;
                    error(parsed.path() + " 读取或解析失败");
                }
                case READY -> {
                    if (parsed.parsedJava()) parsedJava++;
                    pending.add(parsed);
                    pendingChunks += parsed.chunks().size();
                    if (pendingChunks >= EmbeddingClient.BATCH_SIZE || pending.size() >= EmbeddingClient.BATCH_SIZE) flush();
                }
            }
        }

        private void flush() throws SQLException, IOException {
            if (pending.isEmpty()) return;
            List<float[]> vectors;
            try {
                var texts = pending.stream().flatMap(file -> file.chunks().stream()).map(CodeChunk::toEmbeddingText).toList();
                vectors = embedding.embedAll(texts);
            } catch (IOException unavailable) {
                CancellationContext.throwIfCancelled();
                failed += pending.size();
                error(pending.size() + " 个文件向量化失败，保留已有索引。请检查 Embedding 配置和服务状态。");
                resetBatch();
                return;
            }
            var replacements = new ArrayList<VectorStore.FileIndex>(pending.size());
            int vector = 0;
            for (Parsed file : pending) {
                var entries = new ArrayList<VectorStore.Entry>(file.chunks().size());
                for (CodeChunk chunk : file.chunks()) entries.add(new VectorStore.Entry(chunk, vectors.get(vector++)));
                replacements.add(new VectorStore.FileIndex(file.path(), file.hash(), entries, file.relations()));
            }
            store.replaceFiles(replacements, List.of());
            updated += pending.size();
            resetBatch();
        }

        private void resetBatch() {
            pending.clear();
            pendingChunks = 0;
        }

        private void error(String message) {
            if (errors.size() < 5) errors.add(message);
        }
    }
}
