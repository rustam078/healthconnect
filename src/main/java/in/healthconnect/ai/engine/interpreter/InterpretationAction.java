package in.healthconnect.ai.engine.interpreter;

/**
 * Structured actions that {@link MessageInterpreter} can return for a user message.
 */
public enum InterpretationAction {
    START_INTENT,
    PROVIDE_INPUT,
    SELECT_OPTION,
    ACCEPT_SUGGESTION,
    REJECT_SUGGESTION,
    CONFIRM_ACTION,
    DECLINE_ACTION,
    CHANGE_VALUE,
    ASK_QUESTION,
    SWITCH_INTENT,
    CANCEL_FLOW,
    UNKNOWN
}
