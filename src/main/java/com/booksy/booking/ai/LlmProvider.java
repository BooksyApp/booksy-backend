package com.booksy.booking.ai;

import java.util.List;
import java.util.Map;

/**
 * A language model behind the receptionist. Messages and tool definitions use the content-block
 * shape (role + list of text / tool_use / tool_result blocks); a provider whose wire format differs
 * translates inside its own class. Nothing outside the provider knows which vendor answered.
 */
public interface LlmProvider {

    String id();

    /** A key is entered, so calling it is possible. */
    boolean configured();

    record ToolCall(String id, String name, Map<String, Object> input) {}

    /** text: what the model said; toolCalls: what it asks us to run; assistantContent: the blocks to append to the conversation. */
    record Turn(String text, List<ToolCall> toolCalls, List<Map<String, Object>> assistantContent) {}

    /** @throws LlmException when the provider cannot answer */
    Turn complete(String system, List<Map<String, Object>> messages, List<Map<String, Object>> tools);

    class LlmException extends RuntimeException {
        public LlmException(String message) {
            super(message);
        }
    }
}
