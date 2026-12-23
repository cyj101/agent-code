package cn.edu.sit.agent.web;

import java.io.IOException;

/**
 * A network-tool failure with a message safe to return to the model and CLI.
 */
public final class WebException extends IOException
{
    public enum Reason
    {INVALID_INPUT, DENIED, RATE_LIMIT, TOO_LARGE, TIMEOUT, UPSTREAM}

    private final Reason reason;

    public WebException(Reason reason, String message)
    {
        super(message);
        this.reason = reason;
    }

    public Reason reason()
    {
        return reason;
    }
}
