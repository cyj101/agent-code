package cn.edu.sit.agent.cli;

import cn.edu.sit.agent.rag.CodeIndex;
import cn.edu.sit.agent.rag.CodeRetriever;
import cn.edu.sit.agent.rag.SearchResultFormatter;

import java.io.IOException;
import java.io.PrintWriter;
import java.sql.SQLException;
import java.util.Set;

final class RagCommands
{
    private static final Set<String> NAMES = Set.of("/index", "/search", "/graph");

    private RagCommands()
    {
    }

    static boolean matches(String name)
    {
        return NAMES.contains(name);
    }

    static void execute(String line, CodeIndex index, CodeRetriever retriever, PrintWriter output)
    {
        String[] parts = line.split("\\s+", 2);
        String argument = parts.length == 2 ? parts[1].strip() : "";
        if (index == null)
        {
            output.println("代码索引不可用。可用 glob_files 或 grep_code 实时查找。");
            return;
        }
        try
        {
            switch (parts[0])
            {
                case "/index" ->
                {
                    if (argument.isEmpty()) printIndex(index.index(), output);
                    else output.println("用法：/index");
                }
                case "/search" ->
                {
                    if (argument.isEmpty()) output.println("用法：/search <问题>");
                    else output.println(SearchResultFormatter.formatForCli(
                            retriever.search(argument, CodeRetriever.DEFAULT_TOP_K)));
                }
                case "/graph" ->
                {
                    if (argument.isEmpty()) output.println("用法：/graph <类或方法名>");
                    else printGraph(retriever.graph(argument), output);
                }
                default -> throw new IllegalArgumentException("未知的代码检索命令");
            }
        } catch (InterruptedException interrupted)
        {
            Thread.currentThread().interrupt();
            output.println("代码检索命令已中断。");
        } catch (IllegalArgumentException invalid)
        {
            output.println(invalid.getMessage());
        } catch (IOException | SQLException | cn.edu.sit.agent.policy.PolicyException failure)
        {
            output.println("代码检索命令失败。请检查索引目录、权限和 Embedding 配置后重试。");
        }
    }

    private static void printIndex(CodeIndex.Report report, PrintWriter output)
    {
        output.printf("  扫描 %d 个文件，解析 %d 个 Java 文件，索引现有 %d 个代码块、%d 条关系%n",
                report.scanned(), report.parsedJava(), report.chunks(), report.relations());
        output.printf("  更新 %d，未变 %d，移除 %d，跳过 %d，失败 %d%n",
                report.updated(), report.unchanged(), report.removed(), report.skipped(), report.failed());
        report.errors().forEach(error -> output.println("  " + error));
    }

    private static void printGraph(CodeRetriever.Graph graph, PrintWriter output)
    {
        if (!graph.indexed()) output.println("当前项目还没有代码索引，请先运行 /index。");
        else if (graph.relations().isEmpty()) output.println("未找到该符号的关系。");
        for (var relation : graph.relations())
        {
            output.printf("  %s ├─ %s ──> %s (%s)%n",
                    relation.fromName(), relation.relationType(), relation.toName(), relation.fromFile());
        }
        if (graph.partial()) output.println("  已达到关系显示上限。");
    }
}
