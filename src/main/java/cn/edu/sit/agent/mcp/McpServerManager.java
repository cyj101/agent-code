package cn.edu.sit.agent.mcp;

import cn.edu.sit.agent.mcp.config.McpConfigLoader;
import cn.edu.sit.agent.mcp.config.McpConfigLoader.Definition;
import cn.edu.sit.agent.mcp.jsonrpc.JsonRpcException;
import cn.edu.sit.agent.runtime.CancellationContext;
import cn.edu.sit.agent.tool.Tool;
import cn.edu.sit.agent.tool.ToolException;
import cn.edu.sit.agent.tool.ToolRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.*;
import java.util.function.Function;
import java.util.function.Predicate;

import static cn.edu.sit.agent.tool.ToolExecutionResult.Error.*;

/**
 * Owns MCP connections and the registrations that belong to their current generation.
 */
public final class McpServerManager implements AutoCloseable
{
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final ToolRegistry registry;
    private final Path project;
    private final Function<String, String> values;
    private final Predicate<Definition> approveProject;
    private final Map<String, Server> servers = new TreeMap<>();
    private final List<String> notices;
    private volatile boolean closed;

    public McpServerManager(ToolRegistry registry, Path userRoot, Path project, Function<String, String> values,
                            Predicate<Definition> approveProject)
    {
        this.registry = registry;
        this.project = project.toAbsolutePath().normalize();
        this.values = values;
        this.approveProject = approveProject;
        var config = McpConfigLoader.load(userRoot, project);
        notices = config.notices();
        config.servers().forEach(definition -> servers.put(definition.name(), new Server(definition)));
    }

    public List<String> notices()
    {
        return notices;
    }

    public record Status(String name, String transport, String state, int tools, String detail)
    {
    }

    public void pruneDisconnected()
    {
        for (Server server : servers.values())
            synchronized (server)
            {
                disconnectIfClosed(server);
            }
    }

    public List<Status> statuses()
    {
        var result = new ArrayList<Status>();
        for (Server server : servers.values())
        {
            synchronized (server)
            {
                disconnectIfClosed(server);
                var config = server.definition.config();
                result.add(new Status(server.definition.name(), config == null ? "-" : config.type(), server.state,
                        server.tools.size(), server.detail));
            }
        }
        return List.copyOf(result);
    }

    public List<String> logs(String name)
    {
        var server = servers.get(name);
        if (server == null) throw new IllegalArgumentException("找不到该 MCP 服务。");
        synchronized (server.log)
        {
            return List.copyOf(server.log);
        }
    }

    public void startAll()
    {
        var ready = servers.values().stream().filter(this::authorize).toList();
        if (ready.isEmpty()) return;
        var pool = Executors.newFixedThreadPool(Math.min(4, ready.size()), action ->
        {
            var thread = new Thread(action, "agent-mcp-connect");
            thread.setDaemon(true);
            return thread;
        });
        try
        {
            for (Server server : ready) pool.submit(() -> connect(server));
            pool.shutdown();
            // Workers impose their own handshake and discovery deadline.
            while (!pool.awaitTermination(1, TimeUnit.SECONDS))
            {
            }
        } catch (InterruptedException interrupted)
        {
            Thread.currentThread().interrupt();
        } finally
        {
            pool.shutdownNow();
        }
    }

    public boolean restart(String name)
    {
        Server server = servers.get(name);
        if (server == null) throw new IllegalArgumentException("找不到该 MCP 服务。");
        return authorize(server) && connect(server);
    }

    private boolean authorize(Server server)
    {
        synchronized (server)
        {
            if (closed || server.definition.config() == null) return false;
            if (server.definition.project() && !server.approved)
            {
                server.approved = approveProject.test(server.definition);
                if (!server.approved)
                {
                    server.state = "pending";
                    server.detail = "项目服务待确认。";
                    return false;
                }
            }
            return true;
        }
    }

    private boolean connect(Server server)
    {
        synchronized (server)
        {
            if (closed) return false;
            stop(server);
            server.state = "connecting";
            server.detail = "";
            String stage = "connect";
            var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
            McpClient candidate = null;
            try
            {
                var transport = server.definition.config().transport(project, values, () -> server.log("[stderr] 子进程有诊断输出，内容已隐藏。"));
                try
                {
                    candidate = new McpClient(transport);
                } catch (IOException | RuntimeException failed)
                {
                    transport.close();
                    throw failed;
                }
                stage = "initialize";
                candidate.initialize(deadline);
                server.log("[initialize] ok");
                stage = "tools/list";
                var discovered = candidate.listTools(server.definition.name(), deadline);
                if (closed || !candidate.isOpen()) throw new IOException("MCP 连接已关闭。");
                McpClient generation = candidate;
                List<Tool> replacement = discovered.tools().stream().map(tool -> (Tool) new RemoteTool(server, generation, tool)).toList();
                registry.replaceMcpTools(List.of(), replacement);
                server.client = candidate;
                server.tools = replacement;
                server.state = "connected";
                if (discovered.skipped() != 0)
                    server.detail = "跳过 " + discovered.skipped() + " 个无效或无法校验的工具。";
                server.log("[tools/list] " + replacement.size() + " 个工具。" + server.detail);
                return true;
            } catch (IOException | RuntimeException failed)
            {
                if (candidate != null) candidate.close();
                server.state = "failed";
                server.detail = failed instanceof SocketTimeoutException ? "MCP " + stage + " 超时。"
                        : failed instanceof JsonRpcException rpc ? rpc.getMessage() : "MCP " + stage + " 失败，请检查配置或协议版本。";
                server.log("[" + stage + "] " + server.detail);
                return false;
            }
        }
    }

    private void stop(Server server)
    {
        if (!server.tools.isEmpty()) registry.replaceMcpTools(server.tools, List.of());
        server.tools = List.of();
        if (server.client != null) server.client.close();
        server.client = null;
    }

    private void disconnectIfClosed(Server server)
    {
        if (server.client != null && !server.client.isOpen())
        {
            stop(server);
            server.state = "disconnected";
            server.detail = "连接已断开，使用 /mcp restart 重连。";
            server.log("[disconnect] " + server.detail);
        }
    }

    @Override
    public void close()
    {
        closed = true;
        for (Server server : servers.values())
            synchronized (server)
            {
                stop(server);
            }
    }

    private static final class Server
    {
        final Definition definition;
        final ArrayDeque<String> log = new ArrayDeque<>();
        String state;
        String detail;
        boolean approved;
        McpClient client;
        List<Tool> tools = List.of();

        Server(Definition definition)
        {
            this.definition = definition;
            state = definition.config() == null ? "failed" : "pending";
            detail = definition.error() == null ? "" : definition.error();
            if (!detail.isEmpty()) log("[config] " + detail);
        }

        void log(String entry)
        {
            synchronized (log)
            {
                if (log.size() == 100) log.removeFirst();
                log.addLast(entry);
            }
        }
    }

    private record RemoteTool(Server server, McpClient connection, McpClient.Descriptor descriptor) implements Tool
    {
        @Override
        public String name()
        {
            return descriptor.exposed();
        }

        @Override
        public String description()
        {
            return descriptor.description();
        }

        @Override
        public JsonNode parameters()
        {
            return descriptor.schema().deepCopy();
        }

        @Override
        public String execute(Map<String, Object> args) throws Exception
        {
            if (!connection.isOpen()) throw new ToolException(NOT_EXECUTED, "MCP 连接已断开，工具未执行。");
            server.log("[tools/call] " + name());
            try
            {
                var output = connection.call(descriptor.name(), MAPPER.valueToTree(args));
                if (output.error()) throw new ToolException(EXECUTION_ERROR, "MCP 工具报告失败。\n" + output.text());
                return output.text().isEmpty() ? "[MCP 工具未返回文本]" : output.text();
            } catch (JsonRpcException failure)
            {
                throw new ToolException(EXECUTION_ERROR, failure.getMessage());
            } catch (SocketTimeoutException timeout)
            {
                throw new ToolException(TIMEOUT, "MCP 工具调用超时，执行结果未确认。");
            } catch (InterruptedIOException cancelled)
            {
                throw cancelled;
            } catch (IOException failure)
            {
                CancellationContext.throwIfCancelled();
                throw new ToolException(UNCONFIRMED, "MCP 工具调用未收到有效结果，请核对服务状态。");
            }
        }
    }
}
