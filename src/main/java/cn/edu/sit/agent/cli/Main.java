package cn.edu.sit.agent.cli;

import cn.edu.sit.agent.config.AgentConfig;
import cn.edu.sit.agent.config.ConfigException;
import cn.edu.sit.agent.llm.ChatResponse;
import cn.edu.sit.agent.llm.LlmClient;
import cn.edu.sit.agent.llm.LlmClientFactory;
import cn.edu.sit.agent.llm.LlmFailureClassifier;
import cn.edu.sit.agent.llm.Message;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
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
        LlmClient client = clients.apply(config.hasApiKey() ? config.getProvider() : "mock");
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
                    output.println("   输入普通文本发送给当前模型；mock 模式离线逐字回显");
                }
                case "version" -> output.println("agent-backend v" + version());
                case "exit" -> {
                    return;
                }
                default -> {
                    if (line.startsWith("/")) {
                        String[] parts = line.split("\\s+");
                        if (!"/model".equals(parts[0])) {
                            output.println("未知命令，输入 help 查看帮助。");
                        } else if (parts.length == 1) {
                            output.printf("当前 provider=%s, model=%s%n", client.getProviderName(), client.getModelName());
                        } else if (parts.length == 2) {
                            try {
                                LlmClient selected = clients.apply(parts[1]);
                                client = selected;
                                output.println("已切换到 " + client.getProviderName());
                            } catch (ConfigException e) {
                                output.println(e.getMessage());
                            }
                        } else {
                            output.println("用法：/model 或 /model mock|deepseek");
                        }
                    } else {
                        chat(client, line, output);
                    }
                }
            }
        }
    }

    private static void chat(LlmClient client, String input, PrintWriter output) {
        try {
            ChatResponse response = client.chat(List.of(Message.user(input)), List.of(), delta -> {
                output.print(delta);
                output.flush();
            });
            output.println();
            if (response.hasToolCalls()) {
                output.printf("模型返回 %d 个工具调用，本阶段尚不执行。%n", response.toolCalls().size());
            }
            String reason = response.finishReason();
            if ("length".equals(reason)) {
                output.println("回答因长度限制被截断。");
            } else if ("content_filter".equals(reason)) {
                output.println("模型响应受到内容过滤。");
            } else if ("aborted".equals(reason) || "insufficient_system_resource".equals(reason)) {
                output.println("模型未完成回答，请稍后重试。");
            }
        } catch (IOException failure) {
            output.println();
            output.println("请求失败：" + LlmFailureClassifier.describe(failure));
        }
    }

    static String version() {
        String implementationVersion = Main.class.getPackage().getImplementationVersion();
        return implementationVersion == null ? "1.0-SNAPSHOT" : implementationVersion;
    }
}
