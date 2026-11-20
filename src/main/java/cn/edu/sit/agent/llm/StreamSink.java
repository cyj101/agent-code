package cn.edu.sit.agent.llm;

/** Incremental model output; implementations may flush text directly to a consumer. */
@FunctionalInterface
public interface StreamSink {
    StreamSink NO_OP = delta -> { };

    void onContentDelta(String delta);

    default void onReasoningDelta(String delta) {
    }
}
