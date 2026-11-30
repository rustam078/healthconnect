package in.healthconnect.ai.conversation.entity;

// Who produced a conversation message: the user, the assistant (LLM reply), or a tool call's result.
public enum MessageRole {
    USER, ASSISTANT, TOOL
}
