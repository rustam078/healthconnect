package in.healthconnect.ai.intent.flow;

// Flow ka step kis kism ka hai: COLLECT (slot bharo), SELECT (list se chuno), LIST (paginated list),
// TOOL (API call), CONFIRM (yes/no), RESPOND (detail dikhao), QA (grounded sawaal-jawab).
public enum StepType {
    COLLECT,
    SELECT,
    LIST,
    TOOL,
    CONFIRM,
    RESPOND,
    QA
}