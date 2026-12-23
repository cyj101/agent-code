package cn.edu.sit.agent.policy;

import cn.edu.sit.agent.memory.StoragePaths;
import cn.edu.sit.agent.util.Json;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

public final class AuditLog
{
    public enum Outcome
    {allow, deny, error}

    public enum Approver
    {hitl, policy, none}

    public enum Stage
    {start, finish}

    public record Entry(String timestamp, String callId, String tool, String risk, String arguments,
                        Stage stage, Outcome outcome, Approver approver, String detail)
    {
    }

    // Serialize overlapping locks in this JVM. The file lock coordinates separate processes.
    private static final ReentrantLock[] LOCKS = java.util.stream.IntStream.range(0, 32)
            .mapToObj(index -> new ReentrantLock()).toArray(ReentrantLock[]::new);
    private final Path root;
    private final Clock clock;

    public AuditLog(Path dataRoot)
    {
        this(dataRoot, Clock.systemDefaultZone());
    }

    AuditLog(Path dataRoot, Clock clock)
    {
        root = dataRoot;
        this.clock = clock;
    }

    public void append(String callId, String tool, String risk, String preview, Stage stage,
                       Outcome outcome, Approver approver, String detail) throws IOException
    {
        var now = clock.instant().atZone(clock.getZone());
        var entry = new Entry(now.toOffsetDateTime().toString(), callId, tool, risk, preview,
                stage, outcome, approver, detail);
        var paths = new StoragePaths(root);
        paths.directory("audit");
        Path file = paths.resolve("audit/" + now.toLocalDate() + ".jsonl");
        var lock = lockFor(file);
        lock.lock();
        try (var channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.READ,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS); var ignored = channel.lock())
        {
            repairTail(channel);
            channel.position(channel.size());
            var bytes = ByteBuffer.wrap((Json.write(entry) + "\n").getBytes(StandardCharsets.UTF_8));
            while (bytes.hasRemaining()) channel.write(bytes);
            channel.force(false);
        } finally
        {
            lock.unlock();
        }
    }

    public List<Entry> recent(int limit) throws IOException
    {
        if (limit < 1 || limit > 200) throw new IllegalArgumentException("审计条数必须在 1–200");
        if (Files.notExists(root)) return List.of();
        var paths = new StoragePaths(root);
        Path audit = paths.resolve("audit");
        if (Files.notExists(audit)) return List.of();
        List<String> files;
        try (var stream = Files.list(audit))
        {
            files = stream.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    .map(path -> path.getFileName().toString()).filter(AuditLog::dailyFile)
                    .sorted(Comparator.reverseOrder()).toList();
        }
        var results = new ArrayList<Entry>(limit);
        for (String name : files)
        {
            var rows = new ArrayDeque<Entry>();
            Path file = paths.resolve("audit/" + name);
            var lock = lockFor(file);
            lock.lock();
            try (var channel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
                 var ignored = channel.lock(0, Long.MAX_VALUE, true))
            {
                var reader = new java.io.BufferedReader(java.nio.channels.Channels.newReader(channel, StandardCharsets.UTF_8));
                for (String line; (line = reader.readLine()) != null; )
                {
                    Entry entry;
                    try
                    {
                        entry = Json.read(line, Entry.class);
                    } catch (com.fasterxml.jackson.core.JsonProcessingException invalid)
                    {
                        if (reader.readLine() != null) throw new IOException("审计日志中段存在损坏的记录");
                        break; // A process may have ended during its last append.
                    }
                    if (entry == null) throw new IOException("审计记录为空");
                    if (rows.size() == limit - results.size()) rows.removeFirst();
                    rows.addLast(entry);
                }
            } finally
            {
                lock.unlock();
            }
            rows.descendingIterator().forEachRemaining(results::add);
            if (results.size() == limit) break;
        }
        return List.copyOf(results);
    }

    private static ReentrantLock lockFor(Path file)
    {
        return LOCKS[Math.floorMod(file.hashCode(), LOCKS.length)];
    }

    /**
     * Keep only completed JSONL lines when recovering after an interrupted append.
     */
    private static void repairTail(FileChannel channel) throws IOException
    {
        long end = channel.size();
        var bytes = ByteBuffer.allocate(4096);
        while (end > 0)
        {
            long start = Math.max(0, end - bytes.capacity());
            bytes.clear().limit((int) (end - start));
            channel.position(start);
            while (bytes.hasRemaining())
            {
                if (channel.read(bytes) < 0) throw new IOException("读取审计日志尾部失败");
            }
            for (int i = bytes.position() - 1; i >= 0; i--)
            {
                if (bytes.get(i) == '\n')
                {
                    channel.truncate(start + i + 1);
                    return;
                }
            }
            end = start;
        }
        channel.truncate(0);
    }

    private static boolean dailyFile(String name)
    {
        if (!name.matches("\\d{4}-\\d{2}-\\d{2}\\.jsonl")) return false;
        try
        {
            LocalDate.parse(name.substring(0, 10));
            return true;
        } catch (java.time.format.DateTimeParseException invalid)
        {
            return false;
        }
    }
}
