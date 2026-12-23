package cn.edu.sit.agent.cli;

import cn.edu.sit.agent.config.AgentConfig;
import cn.edu.sit.agent.config.ConfigException;
import cn.edu.sit.agent.agent.Agent;
import cn.edu.sit.agent.agent.PlanExecuteAgent;
import cn.edu.sit.agent.hitl.ApprovalPolicy;
import cn.edu.sit.agent.hitl.HitlToolRegistry;
import cn.edu.sit.agent.llm.LlmClient;
import cn.edu.sit.agent.mcp.McpServerManager;
import cn.edu.sit.agent.policy.PathGuard;
import cn.edu.sit.agent.policy.AuditLog;
import cn.edu.sit.agent.rag.CodeIndex;
import cn.edu.sit.agent.rag.CodeRetriever;
import cn.edu.sit.agent.rag.EmbeddingClient;
import cn.edu.sit.agent.runtime.CancellationToken;
import cn.edu.sit.agent.tool.ToolRegistry;
import cn.edu.sit.agent.memory.*;
import cn.edu.sit.agent.agent.AgentResult;

import java.io.IOException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Scanner;
import java.util.function.Function;

/**
 * Minimal offline REPL shared by the incremental development phases.
 */
public final class Main
{
    private static final Logger LOG = LoggerFactory.getLogger(Main.class);

    private Main()
    {
    }

    public static void main(String[] args)
    {
        // Windows console input can use a legacy code page even with UTF-8 output.
        try (Scanner input = new Scanner(System.console() == null
                ? new InputStreamReader(System.in, StandardCharsets.UTF_8) : System.console().reader()))
        {
            PrintWriter output = new PrintWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8), true);
            AgentConfig config = AgentConfig.load();
            Path dataRoot = Path.of(System.getProperty("agent.home", config.getAgentHome().toString()));
            run(config, input, output, null, Path.of("."), dataRoot);
        } catch (ConfigException e)
        {
            LOG.error("启动失败：{}", e.getMessage());
            System.exit(1);
        }
    }

    static void run(AgentConfig config, Scanner input, PrintWriter output)
    {
        run(config, input, output, null);
    }

    static void run(AgentConfig config, Scanner input, PrintWriter output, Function<String, LlmClient> clients)
    {
        run(config, input, output, clients, Path.of("."));
    }

    static void run(AgentConfig config, Scanner input, PrintWriter output,
                    Function<String, LlmClient> clients, Path projectRoot)
    {
        run(config, input, output, clients, projectRoot, null);
    }

    static void run(AgentConfig config, Scanner input, PrintWriter output,
                    Function<String, LlmClient> clients, Path projectRoot, Path dataRoot)
    {
        var models = new ModelCommands(config, output, dataRoot, clients);
        LlmClient client = models.startupClient();
        CodeIndex codeIndex = createIndex(config, projectRoot, dataRoot, output);
        CodeRetriever codeRetriever = codeIndex == null ? null : new CodeRetriever(codeIndex);
        AuditLog audit = dataRoot == null ? null : new AuditLog(dataRoot);
        var hitl = new HitlToolRegistry(new ConsoleHitlHandler(input, output), audit);
        ToolRegistry tools = ToolRegistry.forProject(projectRoot, codeRetriever, config).withHitl(hitl);
        try (var mcp = new McpServerManager(tools, dataRoot, projectRoot, config::configuredValue,
                definition -> McpCommands.approve(definition, input, output)))
        {
            mcp.notices().forEach(output::println);
            mcp.startAll();
            MemoryManager memory = openMemory(client, projectRoot, dataRoot, output);
            Agent agent = new Agent(client, tools, memory);
            output.printf("agent-backend v%s · Java %d · provider=%s · key=%s%n",
                    version(), Runtime.version().feature(), client.getProviderName(),
                    "mock".equals(client.getProviderName()) ? "未配置" : "****");
            LOG.debug("REPL 已就绪：{}", config);
            while (true)
            {
                mcp.pruneDisconnected();
                output.print("agent-backend> ");
                output.flush();
                String line;
                synchronized (input)
                {
                    if (!input.hasNextLine())
                    {
                        output.println();
                        return;
                    }
                    line = input.nextLine().strip();
                }
                switch (line)
                {
                    case "" ->
                    {
                    }
                    case "help" ->
                    {
                        output.println("   help      显示帮助");
                        output.println("   version   显示版本");
                        output.println("   exit      退出");
                        output.println("   /model · /model list · /model <provider> [model]   查看或切换模型");
                        output.println("   /model add <provider> <model> · /model refresh <provider>");
                        output.println("   /plan <任务>   生成 DAG 计划，审阅后分批执行");
                        output.println("   /team <任务>   规划、分工执行并复核");
                        output.println("   /save [--global] <内容> · /memory [confirm <候选ID>] · /context");
                        output.println("   /compact · /clear（保留本机历史与长期记忆） · /resume [会话ID]");
                        output.println("   /index · /search <问题> · /graph <类或方法名>");
                        output.println("   /policy [auto|plan|ask] · /audit [条数]");
                        output.println("   /mcp · /mcp logs <name> · /mcp restart <name>");
                        output.println("   计划演示：/plan 读取 pom.xml、列出 src 结构，最后汇总");
                        output.println("   输入普通文本发送给当前模型；mock 模式离线逐字回显");
                        output.println("   mock 演示：列出当前目录，或 echo 文本");
                        output.println("   并行演示：并行读取 3 个文件并分别汇报（读取 a.java、b.java、c.java）");
                        output.println("   联网演示：搜索 Java 17 的 LTS 支持（默认使用离线示例）");
                        output.println("   文件演示：把 demo/Hello.java 的 Hello World 改成 Hello Agent，然后编译运行");
                    }
                    case "version" -> output.println("agent-backend v" + version());
                    case "exit" ->
                    {
                        return;
                    }
                    default ->
                    {
                        if (line.startsWith("/"))
                        {
                            String[] parts = line.split("\\s+");
                            if (MemoryCommands.matches(parts[0]))
                            {
                                MemoryCommands.execute(line, memory, tools.definitions(), output);
                            } else if ("/policy".equals(parts[0]))
                            {
                                PolicyCommands.policy(parts, hitl, output);
                            } else if ("/audit".equals(parts[0]))
                            {
                                PolicyCommands.audit(parts, audit, output);
                            } else if ("/mcp".equals(parts[0]))
                            {
                                McpCommands.execute(parts, mcp, output);
                            } else if (RagCommands.matches(parts[0]))
                            {
                                RagCommands.execute(line, codeIndex, codeRetriever, output);
                            } else if ("/team".equals(parts[0]))
                            {
                                String goal = line.substring(5).strip();
                                if (goal.isEmpty())
                                {
                                    output.println("用法：/team <任务>");
                                } else
                                {
                                    var token = new CancellationToken();
                                    try (var scope = hitl.beginTask(token))
                                    {
                                        var status = TeamCommands.run(goal, client, tools, memory, output, token);
                                        if (status == AgentResult.Status.COMPLETED) extract(memory, goal, output);
                                    }
                                }
                            } else if ("/plan".equals(parts[0]))
                            {
                                String goal = line.substring(5).strip();
                                if (goal.isEmpty())
                                {
                                    output.println("用法：/plan <任务>");
                                } else
                                {
                                    runPlan(goal, client, tools, memory, input, output, hitl);
                                }
                            } else if ("/model".equals(parts[0]))
                            {
                                var requested = models.execute(parts, client);
                                if (requested != null && models.saveSwitch(requested))
                                {
                                    client = requested.client();
                                    memory = openMemory(client, projectRoot, dataRoot, output);
                                    agent = new Agent(client, tools, memory);
                                    output.printf("已切换到 %s（%s），已开始新会话%n", client.getProviderName(), client.getModelName());
                                }
                            } else
                            {
                                output.println("未知命令，输入 help 查看帮助。");
                            }
                        } else if (hitl.policy() == ApprovalPolicy.PLAN)
                        {
                            runPlan(line, client, tools, memory, input, output, hitl);
                        } else
                        {
                            var token = new CancellationToken();
                            try (var scope = hitl.beginTask(token))
                            {
                                ConsoleAgentListener listener = new ConsoleAgentListener(output);
                                var result = agent.run(line, token, listener);
                                listener.finish(result);
                                if (result.status() == AgentResult.Status.COMPLETED) extract(memory, line, output);
                                String notice = memory.drainNotice();
                                if (!notice.isEmpty()) output.println(notice);
                            }
                        }
                    }
                }
            }
        }
    }

    private static MemoryManager openMemory(LlmClient client, Path projectRoot, Path dataRoot, PrintWriter output)
    {
        try
        {
            return dataRoot == null ? new MemoryManager(client) : MemoryManager.persistent(client, dataRoot, projectRoot);
        } catch (IOException | RuntimeException failure)
        {
            output.println("持久化初始化失败，仅使用临时会话；/save 与 /resume 不可用。");
            return new MemoryManager(client);
        }
    }

    private static void runPlan(String goal, LlmClient client, ToolRegistry tools, MemoryManager memory,
                                Scanner input, PrintWriter output, HitlToolRegistry hitl)
    {
        var token = new CancellationToken();
        try (var scope = hitl.beginTask(token))
        {
            var review = new ConsolePlanReview(input, output);
            var result = new PlanExecuteAgent(client, tools, review, 2, memory).run(goal, token, review);
            memory.add(cn.edu.sit.agent.llm.Message.user(goal), ConversationHistory.Origin.USER);
            memory.add(cn.edu.sit.agent.llm.Message.assistant(result.content()), ConversationHistory.Origin.ASSISTANT);
            memory.endRun();
            output.println(result.content());
            if (result.status() == AgentResult.Status.COMPLETED) extract(memory, goal, output);
        }
    }

    static String version()
    {
        String implementationVersion = Main.class.getPackage().getImplementationVersion();
        return implementationVersion == null ? "1.0-SNAPSHOT" : implementationVersion;
    }

    private static CodeIndex createIndex(AgentConfig config, Path projectRoot, Path dataRoot, PrintWriter output)
    {
        if (dataRoot == null) return null;
        var settings = config.embedding();
        try
        {
            var embedding = new EmbeddingClient(settings.provider(), settings.model(), settings.baseUrl(), settings.apiKey());
            return new CodeIndex(new PathGuard(projectRoot), dataRoot, embedding);
        } catch (IllegalArgumentException invalid)
        {
            output.println("代码索引不可用。 " + invalid.getMessage());
            return null;
        }
    }

    private static void extract(MemoryManager memory, String original, PrintWriter output)
    {
        try
        {
            int count = memory.extractCandidates(original);
            if (count > 0) output.println("发现 " + count + " 条待确认记忆候选；/memory 查看，确认前不会注入。");
        } catch (IOException | RuntimeException e)
        {
            output.println("自动候选提取未完成，不影响本次任务结果。");
        }
    }
}
