package in.healthconnect.ai.engine.dto;

// What one agent turn returns to the client: the session id, assistant reply, token usage,
// optional Phase 1/2 interpreter debug metadata, and optional Phase 3 flow execution diagnostics.
public record AgentReply(
        String sessionId,
        String reply,
        Integer promptTokens,
        Integer completionTokens,
        Integer totalTokens,
        InterpreterDebugView interpreterDebug,
        FlowExecutionView flowExecution
) {
    public AgentReply(String sessionId, String reply,
                      Integer promptTokens, Integer completionTokens, Integer totalTokens) {
        this(sessionId, reply, promptTokens, completionTokens, totalTokens, null, null);
    }

    public AgentReply(String sessionId, String reply,
                      Integer promptTokens, Integer completionTokens, Integer totalTokens,
                      InterpreterDebugView interpreterDebug) {
        this(sessionId, reply, promptTokens, completionTokens, totalTokens, interpreterDebug, null);
    }

    public AgentReply withInterpreterDebug(InterpreterDebugView debug) {
        return new AgentReply(sessionId, reply, promptTokens, completionTokens, totalTokens, debug, flowExecution);
    }

    public AgentReply withDiagnostics(InterpreterDebugView debug, FlowExecutionView flow) {
        return new AgentReply(sessionId, reply, promptTokens, completionTokens, totalTokens, debug, flow);
    }
}
