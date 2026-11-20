package cn.edu.sit.agent.cli;

import cn.edu.sit.agent.config.AgentConfig;
import cn.edu.sit.agent.config.ConfigException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.Scanner;

/** Minimal offline REPL shared by the incremental development phases. */
public final class Main {
    private static final Logger LOG = LoggerFactory.getLogger(Main.class);

    private Main() {
    }

    public static void main(String[] args) {

        try (Scanner input = new Scanner(System.in, StandardCharsets.UTF_8)) {
            PrintWriter output = new PrintWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8), true);
            run(AgentConfig.load(), input, output);
        } catch (ConfigException e) {
            LOG.error("启动失败：{}", e.getMessage());
            System.exit(1);
        }
    }

    static void run(AgentConfig config, Scanner input, PrintWriter output) {
        output.printf("agent-backend v%s · Java %d · provider=%s · key=%s%n",
                version(), Runtime.version().feature(), config.getProvider(), config.maskedApiKey());
        LOG.debug("REPL 已就绪：{}", config);
        while (true) {
            output.print("agent-backend> ");
            output.flush();
            if (!input.hasNextLine()) {
                output.println();
                return;
            }
            switch (input.nextLine().strip()) {
                case "" -> { }
                case "help" -> {
                    output.println("   help      显示帮助");
                    output.println("   version   显示版本");
                    output.println("   exit      退出");
                }
                case "version" -> output.println("agent-backend v" + version());
                case "exit" -> {
                    return;
                }
                default -> output.println("未知命令，输入 help 查看帮助。");
            }
        }
    }

    static String version() {
        String implementationVersion = Main.class.getPackage().getImplementationVersion();
        return implementationVersion == null ? "1.0-SNAPSHOT" : implementationVersion;
    }
}
