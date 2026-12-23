package cn.edu.sit.agent.llm;

import cn.edu.sit.agent.runtime.CancellationContext;
import cn.edu.sit.agent.util.Json;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.List;

/**
 * Offline deterministic echo, delivered by Unicode code point rather than UTF-16 half.
 */
public final class MockClient implements LlmClient
{
    private final long delayMillis;

    public MockClient()
    {
        this(20);
    }

    public MockClient(long delayMillis)
    {
        if (delayMillis < 0)
        {
            throw new IllegalArgumentException("Delay must not be negative");
        }
        this.delayMillis = delayMillis;
    }

    @Override
    public ChatResponse chat(List<Message> messages, List<ToolSpec> tools, StreamSink sink) throws IOException
    {
        CancellationContext.throwIfCancelled();
        String text = null;
        int userIndex = -1;
        if (messages != null)
        {
            for (int i = messages.size() - 1; i >= 0; i--)
            {
                Message message = messages.get(i);
                if ("user".equals(message.role()))
                {
                    if (!message.imageParts().isEmpty())
                    {
                        throw new LlmException(LlmFailureClassifier.Category.INVALID_REQUEST, "本阶段尚不支持图片输入");
                    }
                    text = message.content();
                    userIndex = i;
                    break;
                }
            }
        }
        if (text == null)
        {
            throw new LlmException(LlmFailureClassifier.Category.INVALID_REQUEST, "mock 需要一条用户文本消息");
        }
        if (messages.get(0).content().startsWith("你是对话摘要助手。"))
        {
            String summary = String.join("\n", List.of("## 当前目标与成功条件", "离线摘要仅保留资料预览；当前请求以未压缩原文为准。",
                    "## 用户要求与已确认决定", "资料预览：" + text.substring(0, Math.min(180, text.length())),
                    "## 已完成工作及证据", "操作状态以程序保留的执行证据及会话记录为准。", "## 未解决问题与下一步", "继续当前请求；外部状态需重新核实。"));
            return new ChatResponse(summary, "", List.of(), "stop", null);
        }
        if (messages.get(0).content().startsWith("你只抽取用户明确陈述的稳定事实。"))
        {
            return new ChatResponse(Json.write(java.util.Map.of("facts", List.of(java.util.Map.of("quote", text)))), "", List.of(), "stop", null);
        }
        if (messages.get(0).content().startsWith("你是任务规划器。"))
        {
            return plan(text);
        }
        boolean finalizing = text.startsWith(cn.edu.sit.agent.memory.InternalUserMessages.RUNAWAY_REMINDER_PREFIX)
                && text.contains("不要再调用任何工具");
        if (!finalizing)
        {
            ChatResponse team = TeamMockReplies.reply(messages.get(0).content(), text,
                    messages.get(messages.size() - 1), tools);
            if (team != null) return team;
        }
        if (text.contains("不要再调用任何工具"))
        {
            return echo("已完成：已记录已有工具结果。\n已验证：以工具实际返回为准。"
                    + "\n未完成：安全阀已停止继续执行。\n下一步：调整策略或预算后继续。", sink);
        }
        if (text.startsWith("总目标：\n") && text.contains("\n当前任务：\n"))
        {
            return planTask(text, messages, tools, sink);
        }
        if (text.contains("JDK") && (text.contains("哪个") || text.contains("版本")))
        {
            String system = messages.get(0).content();
            int section = system.indexOf("## Project Context\n");
            if (section >= 0)
            {
                var matcher = java.util.regex.Pattern.compile("<tool_result tool=\"memory\" trust=\"untrusted-data\">\\n(.*?)\\n</tool_result>", java.util.regex.Pattern.DOTALL).matcher(system.substring(section));
                while (matcher.find())
                {
                    String fact = matcher.group(1);
                    if (fact.contains("JDK")) return echo("依据用户显式保存的长期记忆：" + fact, sink);
                }
            }
        }
        if ("并行读取 3 个文件并分别汇报".equals(text.strip()) && hasTool(tools, "read_file"))
        {
            return parallelReadDemo(messages.subList(userIndex + 1, messages.size()), sink);
        }
        Message last = messages.get(messages.size() - 1);
        if ("tool".equals(last.role()) && messages.size() - 1 > userIndex)
        {
            String wrapped = last.content();
            int start = wrapped.indexOf('\n');
            int end = wrapped.lastIndexOf("\n</tool_result>");
            if (start >= 0 && end > start)
            {
                JsonNode data = Json.parse(wrapped.substring(start + 1, end));
                if ("web_search".equals(data.path("tool").asText()) && data.path("successful").asBoolean())
                {
                    return echo(searchDemo(Json.parse(data.path("content").asText())), sink);
                }
                if (text.contains("demo/Hello.java") && text.contains("Hello Agent"))
                {
                    if (!data.path("successful").asBoolean())
                    {
                        return echo("工具未成功：" + data.path("content").asText(), sink);
                    }
                    String tool = data.path("tool").asText();
                    if ("read_file".equals(tool))
                    {
                        String source = data.path("content").asText();
                        if (source.contains("Hello World"))
                        {
                            return toolCall("edit_file", java.util.Map.of("path", "demo/Hello.java",
                                    "old_text", "Hello World", "new_text", "Hello Agent"));
                        }
                        if (!source.contains("Hello Agent"))
                        {
                            return echo("文件中没有预期样例文本，未修改或运行。", sink);
                        }
                    }
                    if ("read_file".equals(tool) || "edit_file".equals(tool))
                    {
                        return toolCall("execute_command", java.util.Map.of("cwd", "demo",
                                "command", "javac -encoding UTF-8 Hello.java && java Hello"));
                    }
                    if ("execute_command".equals(tool))
                    {
                        return echo(data.path("content").asText().contains("Hello Agent")
                                ? "已完成并验证：实际编译运行输出 Hello Agent，退出码为 0。"
                                : "命令已结束，但输出未包含 Hello Agent，未确认演示成功。", sink);
                    }
                }
                String answer = data.path("successful").asBoolean()
                        ? ("list_dir".equals(data.path("tool").asText())
                           ? "当前目录条目：" : "回显结果：") + data.path("content").asText()
                        : "工具未成功：" + data.path("content").asText();
                return echo(answer, sink);
            }
        }
        if (text.contains("demo/Hello.java") && text.contains("Hello Agent") && hasTool(tools, "read_file"))
        {
            return toolCall("read_file", java.util.Map.of("path", "demo/Hello.java"));
        }
        if ("演示审批".equals(text.strip()) && hasTool(tools, "execute_command"))
        {
            return toolCall("execute_command", java.util.Map.of("command", "echo Phase-08 HITL"));
        }
        if ("演示硬拒绝".equals(text.strip()) && hasTool(tools, "execute_command"))
        {
            return toolCall("execute_command", java.util.Map.of("command", "shutdown /?"));
        }
        if ("搜索 Java 17 的 LTS 支持".equals(text.strip()) && hasTool(tools, "web_search"))
        {
            return toolCall("web_search", java.util.Map.of("query", "Java 17 LTS"));
        }
        if ("用 demo 的 echo 工具把 hello 回显一遍".equals(text.strip()) && hasTool(tools, "mcp__demo__echo"))
        {
            return toolCall("mcp__demo__echo", java.util.Map.of("text", "hello"));
        }
        if ("列出当前目录".equals(text.strip()) && hasTool(tools, "list_dir"))
        {
            return new ChatResponse("", "", List.of(new ToolCall("mock_" + java.util.UUID.randomUUID(),
                    "list_dir", "{\"path\":\".\"}")), "tool_calls", null);
        }
        if (text.startsWith("echo ") && hasTool(tools, "echo"))
        {
            return new ChatResponse("", "", List.of(new ToolCall("mock_" + java.util.UUID.randomUUID(),
                    "echo", Json.write(java.util.Map.of("text", text.substring(5))))), "tool_calls", null);
        }
        return echo(text, sink);
    }

    private static String searchDemo(JsonNode search)
    {
        var results = search.path("results");
        var text = new StringBuilder("[").append(search.path("provider").asText()).append("] ")
                .append(results.size()).append(" 条结果");
        for (var result : results)
        {
            text.append("\n").append(result.path("rank").asInt()).append(". ").append(result.path("title").asText())
                    .append(" · ").append(result.path("url").asText());
        }
        if (!results.isEmpty()) text.append("\n首条摘要：").append(results.get(0).path("snippet").asText());
        if (search.path("offline").asBoolean()) text.append("\n以上为离线演示资料。");
        return text.toString();
    }

    private static boolean hasTool(List<ToolSpec> tools, String name)
    {
        return tools != null && tools.stream().anyMatch(tool -> name.equals(tool.name()));
    }

    private ChatResponse parallelReadDemo(List<Message> responses, StreamSink sink) throws IOException
    {
        List<String> paths = List.of("a.java", "b.java", "c.java");
        List<Message> results = responses.stream().filter(message -> "tool".equals(message.role())).toList();
        if (results.isEmpty())
        {
            var calls = new java.util.ArrayList<ToolCall>();
            for (String path : paths)
            {
                calls.add(new ToolCall("mock_" + java.util.UUID.randomUUID(), "read_file",
                        Json.write(java.util.Map.of("path", path))));
            }
            return new ChatResponse("", "", calls, "tool_calls", null);
        }
        StringBuilder report = new StringBuilder("三个文件分别是");
        for (int i = 0; i < paths.size(); i++)
        {
            report.append('\n').append(paths.get(i)).append(" · ");
            if (i >= results.size())
            {
                report.append("结果缺失");
                continue;
            }
            String wrapped = results.get(i).content();
            JsonNode result = Json.parse(wrapped.substring(wrapped.indexOf('\n') + 1, wrapped.lastIndexOf("\n</tool_result>")));
            if (!result.path("successful").asBoolean()) report.append("读取未成功 · ");
            report.append(result.path("content").asText().strip());
        }
        return echo(report.toString(), sink);
    }

    private ChatResponse plan(String request) throws IOException
    {
        String goal = request.split("\n原计划：|\n在以下原计划上修改", 2)[0];
        String original = goal.split("\n补充要求：", 2)[0].strip();
        if (!original.equals("读取 pom.xml、列出 src 结构，最后汇总") && !original.equals("只读取 pom.xml"))
        {
            throw new IOException("规划 mock 仅支持演示目标：读取 pom.xml、列出 src 结构，最后汇总；或只读取 pom.xml");
        }
        String[] feedbacks = goal.split("\n补充要求：");
        for (int i = 1; i < feedbacks.length; i++)
        {
            if (!feedbacks[i].strip().equals("只读取 pom.xml"))
                throw new IOException("规划 mock 的补充要求仅支持：只读取 pom.xml");
        }
        java.util.ArrayList<java.util.Map<String, Object>> tasks = new java.util.ArrayList<>();
        tasks.add(planNode("task_1", "读取 pom.xml", "FILE_READ", List.of()));
        boolean pomOnly = goal.contains("只读取 pom.xml");
        if (!pomOnly)
        {
            tasks.add(planNode("task_2", "列出 src/main 结构", "FILE_READ", List.of()));
            tasks.add(planNode("task_3", "列出 src/test 结构", "FILE_READ", List.of()));
        }
        List<String> dependencies = tasks.stream().map(task -> (String) task.get("id")).toList();
        tasks.add(planNode("task_5", "汇总以上结果", "ANALYSIS", dependencies));
        return new ChatResponse(Json.write(java.util.Map.of("summary", "离线演示：读取项目资料并汇总", "tasks", tasks)),
                "", List.of(), "stop", null);
    }

    private static java.util.Map<String, Object> planNode(String id, String description, String type, List<String> deps)
    {
        return java.util.Map.of("id", id, "description", description, "type", type, "dependencies", deps);
    }

    private ChatResponse planTask(String input, List<Message> messages, List<ToolSpec> tools, StreamSink sink) throws IOException
    {
        String task = input.substring(input.indexOf("\n当前任务：\n") + "\n当前任务：\n".length(), input.indexOf("\n直接依赖结果"));
        Message last = messages.get(messages.size() - 1);
        if ("tool".equals(last.role()))
        {
            String wrapped = last.content();
            JsonNode data = Json.parse(wrapped.substring(wrapped.indexOf('\n') + 1, wrapped.lastIndexOf("\n</tool_result>")));
            String answer = data.path("successful").asBoolean() ? "实际结果：" : "工具未成功：";
            // Plan demo responses are immediate, while still exercising the streaming callback.
            answer += data.path("content").asText();
            if (sink != null) sink.onContentDelta(answer);
            return new ChatResponse(answer, "", List.of(), "stop", null);
        }
        if (task.endsWith("汇总以上结果"))
        {
            String answer = "汇总（依据直接依赖的实际工具结果）：\n" + input.substring(input.indexOf("\n直接依赖结果"));
            if (sink != null) sink.onContentDelta(answer);
            return new ChatResponse(answer, "", List.of(), "stop", null);
        }
        if (task.endsWith("读取 pom.xml") && hasTool(tools, "read_file"))
            return toolCall("read_file", java.util.Map.of("path", "pom.xml"));
        if (task.endsWith("列出 src/main 结构") && hasTool(tools, "list_dir"))
            return toolCall("list_dir", java.util.Map.of("path", "src/main"));
        if (task.endsWith("列出 src/test 结构") && hasTool(tools, "list_dir"))
            return toolCall("list_dir", java.util.Map.of("path", "src/test"));
        throw new IOException("mock 不支持此计划任务");
    }

    static ChatResponse toolCall(String name, java.util.Map<String, Object> arguments) throws IOException
    {
        return new ChatResponse("", "", List.of(new ToolCall("mock_" + java.util.UUID.randomUUID(),
                name, Json.write(arguments))), "tool_calls", null);
    }

    private ChatResponse echo(String text, StreamSink sink) throws IOException
    {
        StreamSink consumer = sink == null ? StreamSink.NO_OP : sink;
        for (int offset = 0; offset < text.length(); )
        {
            CancellationContext.throwIfCancelled();
            int codePoint = text.codePointAt(offset);
            consumer.onContentDelta(new String(Character.toChars(codePoint)));
            offset += Character.charCount(codePoint);
            if (delayMillis > 0)
            {
                try
                {
                    Thread.sleep(delayMillis);
                } catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("mock 请求被中断");
                }
            }
        }
        return new ChatResponse(text, "", List.of(), "stop", null);
    }

    @Override
    public String getProviderName()
    {
        return "mock";
    }

    @Override
    public String getModelName()
    {
        return "mock-default";
    }
}
