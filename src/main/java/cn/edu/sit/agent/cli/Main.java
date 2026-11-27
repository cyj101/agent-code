package cn.edu.sit.agent.cli;

import cn.edu.sit.agent.config.AgentConfig;
import cn.edu.sit.agent.config.ConfigException;
import cn.edu.sit.agent.agent.Agent;
import cn.edu.sit.agent.agent.PlanExecuteAgent;
import cn.edu.sit.agent.llm.LlmClient;
import cn.edu.sit.agent.llm.LlmClientFactory;
import cn.edu.sit.agent.runtime.CancellationToken;
import cn.edu.sit.agent.tool.ToolRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Scanner;
import java.util.function.Function;

/** Minimal offline REPL shared by the incremental development phases. */
public final class Main {
    private static final Logger LOG = LoggerFactory.getLogger(Main.class);

    private Main() {
    }

    public static void main(String[] args) {
        // Windows console input can use a legacy code page even with UTF-8 output.
        try (Scanner input = new Scanner(System.console() == null
                ? new InputStreamReader(System.in, StandardCharsets.UTF_8) : System.console().reader())) {
            PrintWriter output = new PrintWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8), true);
            run(AgentConfig.load(), input, output);
        } catch (ConfigException e) {
            LOG.error("启动失败：{}", e.getMessage());
            System.exit(1);
        }
    }

    static void run(AgentConfig config, Scanner input, PrintWriter output) {
        run(config, input, output, provider -> LlmClientFactory.create(provider, config));
    }

    static void run(AgentConfig config, Scanner input, PrintWriter output, Function<String, LlmClient> clients) {
        run(config, input, output, clients, Path.of("."));
    }

    static void run(AgentConfig config, Scanner input, PrintWriter output,
                    Function<String, LlmClient> clients, Path projectRoot) {
        LlmClient client = clients.apply(config.hasApiKey() ? config.getProvider() : "mock");
        ToolRegistry tools = ToolRegistry.forProject(projectRoot);
        Agent agent = new Agent(client, tools);
        output.printf("agent-backend v%s · Java %d · provider=%s · key=%s%n",
                version(), Runtime.version().feature(), client.getProviderName(), config.maskedApiKey());
        LOG.debug("REPL 已就绪：{}", config);
        while (true) {
            output.print("agent-backend> ");
            output.flush();
            if (!input.hasNextLine()) {
                output.println();
                return;
            }
            String line = input.nextLine().strip();
            switch (line) {
                case "" -> { }
                case "help" -> {
                    output.println("   help      显示帮助");
                    output.println("   version   显示版本");
                    output.println("   exit      退出");
                    output.println("   /model [mock|deepseek]   查看或切换模型");
                    output.println("   /plan <任务>   生成 DAG 计划，审阅后分批执行");
                    output.println("   计划演示：/plan 读取 pom.xml、列出 src 结构，最后汇总");
                    output.println("   输入普通文本发送给当前模型；mock 模式离线逐字回显");
                    output.println("   mock 演示：列出当前目录，或 echo 文本");
                    output.println("   文件演示：把 demo/Hello.java 的 Hello World 改成 Hello Agent，然后编译运行");
                }
                case "version" -> output.println("agent-backend v" + version());
                case "exit" -> {
                    return;
                }
                default -> {
                    if (line.startsWith("/")) {
                        String[] parts = line.split("\\s+");
                        if ("/plan".equals(parts[0])) {
                            String goal = line.substring(5).strip();
                            if (goal.isEmpty()) {
                                output.println("用法：/plan <任务>");
                            } else {
                                ConsolePlanReview review = new ConsolePlanReview(input, output);
                                PlanExecuteAgent planAgent = new PlanExecuteAgent(client, tools, review);
                                output.println(planAgent.run(goal, new CancellationToken(), review).content());
                            }
                        } else if (!"/model".equals(parts[0])) {
                            output.println("未知命令，输入 help 查看帮助。");
                        } else if (parts.length == 1) {
                            output.printf("当前 provider=%s, model=%s%n", client.getProviderName(), client.getModelName());
                        } else if (parts.length == 2) {
                            try {
                                LlmClient selected = clients.apply(parts[1]);
                                Agent selectedAgent = new Agent(selected, tools);
                                client = selected;
                                agent = selectedAgent;
                                output.println("已切换到 " + client.getProviderName() + "，已开始新会话");
                            } catch (ConfigException e) {
                                output.println(e.getMessage());
                            }
                        } else {
                            output.println("用法：/model 或 /model mock|deepseek");
                        }
                    } else {
                        ConsoleAgentListener listener = new ConsoleAgentListener(output);
                        listener.finish(agent.run(line, new CancellationToken(), listener));
                    }
                }
            }
        }
    }

    static String version() {
        String implementationVersion = Main.class.getPackage().getImplementationVersion();
        return implementationVersion == null ? "1.0-SNAPSHOT" : implementationVersion;
    }
}
