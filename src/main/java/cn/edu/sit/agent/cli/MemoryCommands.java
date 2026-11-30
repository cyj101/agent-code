package cn.edu.sit.agent.cli;

import cn.edu.sit.agent.memory.*;
import cn.edu.sit.agent.llm.ToolSpec;

import java.io.*;
import java.time.*;
import java.util.*;

final class MemoryCommands
{
    private MemoryCommands()
    {
    }

    static boolean matches(String name)
    {
        return Set.of("/save", "/memory", "/context", "/compact", "/clear", "/resume").contains(name);
    }

    static void execute(String line, MemoryManager memory, List<ToolSpec> tools, PrintWriter output)
    {
        String[] parts = line.split("\\s+", 2);
        String arg = parts.length == 2 ? parts[1].strip() : "";
        try
        {
            switch (parts[0])
            {
                case "/save" ->
                {
                    String scope = "project";
                    if (arg.startsWith("--global "))
                    {
                        scope = "global";
                        arg = arg.substring(9).strip();
                    }
                    if (arg.isBlank())
                    {
                        output.println("用法：/save [--global] <记忆内容>");
                        break;
                    }
                    show(memory.save(arg, scope), output);
                }
                case "/memory" ->
                {
                    if (arg.startsWith("confirm "))
                    {
                        show(memory.confirm(arg.substring(8).strip()), output);
                        break;
                    }
                    if (!arg.isEmpty())
                    {
                        output.println("用法：/memory 或 /memory confirm <候选ID>");
                        break;
                    }
                    var entries = memory.memories();
                    if (entries.isEmpty()) output.println("暂无可见的长期记忆。");
                    for (MemoryEntry entry : entries)
                        output.println("[" + entry.id() + "] " + entry.content() + " · " + entry.scope()
                                + " · " + Instant.ofEpochMilli(entry.timestamp()).atZone(ZoneId.systemDefault()).toLocalDate()
                                + (entry.candidate() ? " · 待确认候选（不注入）" : " · 用户显式保存"));
                }
                case "/context" -> output.println(memory.report(tools));
                case "/compact" ->
                {
                    var result = memory.compact(tools);
                    output.println(result.summarized() ? "✅ 已压缩上下文：" + result.before() + " → " + result.after() + " token"
                            : result.notice());
                }
                case "/clear" ->
                {
                    memory.clear();
                    output.println("已清空短期上下文；长期记忆和本机 JSONL 历史记录仍保留。");
                }
                case "/resume" ->
                {
                    if (arg.isEmpty())
                    {
                        output.println("当前会话：" + memory.sessionId());
                        output.println("当前项目可恢复会话（/resume <ID>）：");
                        for (String id : memory.sessions()) output.println("  " + id);
                    } else
                    {
                        var restored = memory.resume(arg);
                        output.println("✅ 已恢复上下文；未重放工具操作，外部文件和进程状态需要重新核实。"
                                + (restored.brokenTail() ? " 已忽略损坏尾行。" : "")
                                + (restored.interruptedCalls() > 0 ? " 已标记 " + restored.interruptedCalls() + " 个未确认调用。" : ""));
                    }
                }
                default -> throw new IllegalArgumentException("未知记忆命令");
            }
        } catch (IOException | IllegalArgumentException e)
        {
            output.println("记忆操作失败：" + e.getMessage());
        } catch (RuntimeException e)
        {
            output.println("记忆操作失败，存储组件拒绝访问；未确认持久化成功。");
        }
        String notice = memory.drainNotice();
        if (!notice.isEmpty()) output.println(notice);
    }

    private static void show(LongTermMemory.WriteResult result, PrintWriter output)
    {
        switch (result.status())
        {
            case STORED -> output.println("✅ 已保存记忆（" + result.entry().scope() + " 作用域）");
            case DUPLICATE -> output.println("已有相同记忆，未重复保存。");
            case POSSIBLE_CONFLICT ->
            {
                output.println("检测到疑似冲突，未保存或覆盖；这只是相似度提示，请核对适用范围：");
                for (MemoryEntry existing : result.conflicts()) output.println("  已有：" + existing.content());
                output.println("  新内容：" + result.entry().content());
            }
        }
    }
}
