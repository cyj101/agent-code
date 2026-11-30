package cn.edu.sit.agent.history;

import cn.edu.sit.agent.memory.*;
import cn.edu.sit.agent.llm.*;
import cn.edu.sit.agent.tool.ToolResultBoundary;
import cn.edu.sit.agent.util.Json;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Append-only records and delivery-view checkpoints. Restoring messages never replays tools.
 */
public final class ConversationLedger
{
    public record Record(int version, long sequence, String project, String actor, String event,
                         ConversationHistory.Item item, List<ConversationHistory.Item> view)
    {
    }

    public record Restored(List<ConversationHistory.Item> view, boolean brokenTail, int interruptedCalls)
    {
    }

    private final StoragePaths paths;
    private final Path file;
    private final String project;
    private final String sessionId;
    private long sequence;

    public ConversationLedger(StoragePaths paths, String project) throws IOException
    {
        this.paths = paths;
        this.project = project;
        paths.directory("history");
        sessionId = UUID.randomUUID().toString();
        file = paths.resolve("history/" + sessionId + ".jsonl");
        Files.createFile(file);
        event("main", "session_start", List.of());
    }

    public String sessionId()
    {
        return sessionId;
    }

    public synchronized void message(String actor, ConversationHistory.Item item) throws IOException
    {
        append(new Record(1, ++sequence, project, actor, "message", item, null));
    }

    public synchronized void event(String actor, String event, List<ConversationHistory.Item> view) throws IOException
    {
        append(new Record(1, ++sequence, project, actor, event, null, List.copyOf(view)));
    }

    private void append(Record record) throws IOException
    {
        byte[] bytes = (Json.write(record) + "\n").getBytes(StandardCharsets.UTF_8);
        try (FileChannel channel = FileChannel.open(paths.resolve("history/" + sessionId + ".jsonl"), StandardOpenOption.WRITE, StandardOpenOption.APPEND);
             FileLock ignored = channel.lock())
        {
            ByteBuffer data = ByteBuffer.wrap(bytes);
            while (data.hasRemaining()) channel.write(data);
        }
    }

    public List<String> sessions() throws IOException
    {
        List<String> sessions = new ArrayList<>();
        try (var stream = Files.list(paths.directory("history")))
        {
            for (Path path : stream.sorted().toList())
            {
                String name = path.getFileName().toString();
                if (!name.matches("[a-f0-9-]{36}\\.jsonl") || name.equals(sessionId + ".jsonl")) continue;
                Path safe = paths.resolve("history/" + name);
                try (var reader = Files.newBufferedReader(safe))
                {
                    String line = reader.readLine();
                    if (line != null && project.equals(Json.read(line, Record.class).project()))
                        sessions.add(name.substring(0, 36));
                } catch (IOException | RuntimeException ignored)
                { /* Broken sessions are not advertised. */ }
            }
        }
        return List.copyOf(sessions);
    }

    public Restored restore(String id, String actor) throws IOException
    {
        if (!id.matches("[a-f0-9-]{36}")) throw new IOException("会话 ID 格式无效");
        Path source = paths.resolve("history/" + id + ".jsonl");
        if (Files.size(source) > 64 * 1024 * 1024) throw new IOException("会话记录超过 64MB 恢复上限");
        String content = Files.readString(source);
        String[] lines = content.split("\n", -1);
        List<ConversationHistory.Item> view = new ArrayList<>();
        long previous = 0;
        boolean brokenTail = false;
        for (int i = 0; i < lines.length; i++)
        {
            String line = lines[i];
            if (i == lines.length - 1 && line.isEmpty()) break;
            Record record;
            try
            {
                record = Json.read(line, Record.class);
            } catch (IOException | RuntimeException e)
            {
                int lastRecord = content.endsWith("\n") ? lines.length - 2 : lines.length - 1;
                if (i == lastRecord)
                {
                    brokenTail = true;
                    break;
                }
                throw new IOException("会话记录中段损坏，未恢复", e);
            }
            if (record == null || record.version() != 1 || record.sequence() != previous + 1 || !project.equals(record.project()))
                throw new IOException("会话版本、序号或项目不匹配");
            previous = record.sequence();
            if (!actor.equals(record.actor())) continue;
            if ("message".equals(record.event()))
            {
                if (record.item() == null) throw new IOException("消息记录缺失");
                view.add(record.item());
            } else if (Set.of("view_checkpoint", "history_clear").contains(record.event()))
            {
                if (record.view() == null) throw new IOException("检查点缺失");
                view = new ArrayList<>(record.view());
            } else if (!"session_start".equals(record.event())) throw new IOException("未知会话事件");
        }
        if (previous == 0) throw new IOException("没有可恢复的有效记录");
        // A crash can leave an assistant call without a reply. Settle it as NOT_EXECUTED, never execute it.
        Map<String, ToolCall> pending = new LinkedHashMap<>();
        for (var item : view)
        {
            Message message = item.message();
            for (ToolCall call : message.toolCalls()) pending.put(call.id(), call);
            if ("tool".equals(message.role())) pending.remove(message.toolCallId());
        }
        for (ToolCall call : pending.values())
        {
            String text = ToolResultBoundary.wrap("resume", "NOT_EXECUTED：上次会话已中断，执行结果未确认；未重放此调用。");
            view.add(new ConversationHistory.Item(Message.tool(call.id(), text), ConversationHistory.Origin.TOOL));
        }
        view.removeIf(item -> item.origin() == ConversationHistory.Origin.SYSTEM || InternalUserMessages.isInternal(item));
        try
        {
            ConversationHistory.validate(view);
        } catch (IllegalArgumentException e)
        {
            throw new IOException("恢复后的工具协议不完整", e);
        }
        return new Restored(List.copyOf(view), brokenTail, pending.size());
    }
}
