package cn.edu.sit.agent.policy;

/** Safe rejection message: never includes file contents, credentials or command output. */
public final class PolicyException extends SecurityException {
    public PolicyException(String message) { super(message); }
}
