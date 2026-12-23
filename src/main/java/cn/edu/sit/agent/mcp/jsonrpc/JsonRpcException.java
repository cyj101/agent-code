package cn.edu.sit.agent.mcp.jsonrpc;

import java.io.IOException;

public final class JsonRpcException extends IOException {
    private final int code;

    public JsonRpcException(int code) {
        super("MCP 服务返回 JSON-RPC 错误（" + code + "）。");
        this.code = code;
    }

    public int code() { return code; }
}
