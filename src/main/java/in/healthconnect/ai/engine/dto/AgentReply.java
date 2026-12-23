package in.healthconnect.ai.engine.dto;

import lombok.Builder;

// Ek agent turn ka client ko jaane wala jawab: session id, reply, token usage, aur optional
// interpreter-debug + flow-execution diagnostics. Builder se banao (saare fields positional nahi).
@Builder(toBuilder = true)
public record AgentReply(
        String sessionId,
        String reply,
        Integer promptTokens,
        Integer completionTokens,
        Integer totalTokens,
        InterpreterDebugView interpreterDebug,
        FlowExecutionView flowExecution,
        // Agent ne decide kiya ye kaam uska nahi -> is intent pe switch karo (warna null).
        String handoffIntent
) {
    public AgentReply withInterpreterDebug(InterpreterDebugView debug) {
        return toBuilder().interpreterDebug(debug).build();
    }

    public AgentReply withDiagnostics(InterpreterDebugView debug, FlowExecutionView flow) {
        return toBuilder().interpreterDebug(debug).flowExecution(flow).build();
    }
}
