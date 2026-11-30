package cn.edu.sit.agent.memory;

import cn.edu.sit.agent.util.Json;
import com.fasterxml.jackson.core.type.TypeReference;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * A stable sidecar lock protects the entire read/modify/atomic-replace transaction.
 */
public final class LongTermMemoryFile
{
    private static final Map<Path, ReentrantLock> LOCKS = new ConcurrentHashMap<>();
    private final StoragePaths paths;

    public LongTermMemoryFile(StoragePaths paths) throws IOException
    {
        this.paths = paths;
        paths.directory("memory");
    }

    @FunctionalInterface
    public interface Mutation<T>
    {
        Update<T> apply(List<MemoryEntry> entries) throws IOException;
    }

    public record Update<T>(T result, boolean changed)
    {
    }

    public <T> T transaction(Mutation<T> mutation) throws IOException
    {
        Path file = paths.resolve("memory/long_term_memory.json");
        ReentrantLock local = LOCKS.computeIfAbsent(file, ignored -> new ReentrantLock());
        try
        {
            local.lockInterruptibly();
        } catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new java.io.InterruptedIOException("等待记忆锁已取消");
        }
        try (FileChannel lockChannel = FileChannel.open(paths.resolve("memory/long_term_memory.json.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock ignored = lockChannel.lock())
        {
            List<MemoryEntry> entries = read(file);
            Update<T> update = mutation.apply(entries);
            if (update.changed()) write(entries);
            return update.result();
        } finally
        {
            local.unlock();
        }
    }

    private List<MemoryEntry> read(Path file) throws IOException
    {
        if (!Files.exists(file)) return new ArrayList<>();
        if (Files.size(file) > 8 * 1024 * 1024) throw new IOException("记忆文件超过 8MB 上限，未覆盖");
        try
        {
            List<MemoryEntry> entries = Json.read(Files.readString(file), new TypeReference<List<MemoryEntry>>()
            {
            });
            if (entries == null || entries.stream().anyMatch(Objects::isNull)) throw new IllegalArgumentException();
            return new ArrayList<>(entries);
        } catch (IOException | RuntimeException e)
        {
            Path backup = paths.resolve("memory/long_term_memory.json.corrupt-" + System.currentTimeMillis() + "-" + UUID.randomUUID());
            Files.copy(file, backup); // Never overwrite another backup or the damaged original.
            throw new IOException("记忆文件损坏，已备份；原文件未覆盖，请修复后再使用。", e);
        }
    }

    private void write(List<MemoryEntry> entries) throws IOException
    {
        byte[] bytes = Json.write(entries).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 8 * 1024 * 1024) throw new IOException("记忆超过 8MB 上限，未保存");
        String name = "memory/.memory-" + UUID.randomUUID() + ".tmp";
        Path temp = paths.resolve(name);
        try
        {
            try (FileChannel output = FileChannel.open(temp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE))
            {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) output.write(buffer);
                output.force(true);
            }
            Files.move(paths.resolve(name), paths.resolve("memory/long_term_memory.json"), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally
        {
            Files.deleteIfExists(temp);
        }
    }
}
