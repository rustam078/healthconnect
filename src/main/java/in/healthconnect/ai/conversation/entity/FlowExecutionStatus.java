package in.healthconnect.ai.conversation.entity;

/**
 * Execution lifecycle status of a guided conversation flow stored in {@link AiConversationState}.
 */
public enum FlowExecutionStatus {
    IDLE,
    ACTIVE,
    COMPLETED,
    CANCELLED,
    FAILED
}
