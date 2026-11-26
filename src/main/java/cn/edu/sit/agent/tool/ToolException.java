package cn.edu.sit.agent.tool;

/** An intentional, safe-to-display tool failure; unexpected exceptions stay generic. */
public final class ToolException extends Exception {
    private final ToolExecutionResult.Error error;

    public ToolException(ToolExecutionResult.Error error, String message) {
        super(message);
        this.error = java.util.Objects.requireNonNull(error);
    }

    public ToolExecutionResult.Error error() { return error; }
}
