package in.healthconnect.ai.flow;

// The outcome of running (or resuming) a flow for one turn:
//  - status AWAITING  : the flow paused and needs the user's answer (reply = the question to ask)
//  - status COMPLETED : the flow finished (reply = the final message; data = the collected slots)
// runId ties this turn to the flow run; the client sends it back to continue an AWAITING flow.
public record FlowResult(Integer runId, String intent, String status, String reply, Object data) {
}
