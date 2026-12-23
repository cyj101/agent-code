package cn.edu.sit.agent.mcp;

import cn.edu.sit.agent.mcp.transport.StdioTransport;
import cn.edu.sit.agent.util.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class StdioTransportTest {
    @TempDir Path directory;

    @Test void handshakesAndCallsLocalProcessWhileDrainingStderrAndClosingChild() throws Exception {
        var stderr = new CountDownLatch(1);
        Path pidFile = directory.resolve("pid");
        var transport = new StdioTransport(List.of(javaBin(), "-Xmx64m", "-XX:+UseSerialGC", "-cp", classpath(),
                Probe.class.getName(), pidFile.toString()), directory, Map.of(), stderr::countDown);
        long pid;
        try (var client = new McpClient(transport)) {
            client.initialize(JsonRpcClientTest.deadline());
            assertEquals("mcp__fixture__echo", client.listTools("fixture", JsonRpcClientTest.deadline()).tools().get(0).exposed());
            assertEquals("你好，MCP", client.call("echo", Json.parse("{\"text\":\"你好，MCP\"}")).text());
            assertTrue(stderr.await(2, TimeUnit.SECONDS));
            pid = Long.parseLong(Files.readString(pidFile));
            assertTrue(ProcessHandle.of(pid).orElseThrow().isAlive());
        }
        assertFalse(transport.isOpen());
        if (ProcessHandle.of(pid).isPresent()) ProcessHandle.of(pid).orElseThrow().onExit().get(3, TimeUnit.SECONDS);
        assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false));
    }

    static String javaBin() {
        return Path.of(System.getProperty("java.home"), "bin", File.separatorChar == '\\' ? "java.exe" : "java").toString();
    }

    static String classpath() { return System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")); }

    public static final class Probe {
        public static void main(String[] args) throws Exception {
            Files.writeString(Path.of(args[0]), Long.toString(ProcessHandle.current().pid()));
            System.err.println("fixture diagnostics");
            McpEchoServer.main(args);
        }
    }
}
