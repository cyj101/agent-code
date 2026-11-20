package cn.edu.sit.agent.config;

/** A configuration failure whose message never includes configuration values. */
public final class ConfigException extends RuntimeException {
    public ConfigException(String message) {
        super(message);
    }
}
