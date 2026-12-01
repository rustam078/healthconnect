package in.healthconnect.ai.engine.controller;

import in.healthconnect.ai.engine.dto.AgentReply;
import in.healthconnect.ai.engine.service.AiAgentService;
//import in.healthconnect.ai.engine.service.AssistantChatService;
import in.healthconnect.ai.tool.dto.ToolCallRequest;
import in.healthconnect.ai.tool.executor.ToolExecutor;
import in.healthconnect.ai.tool.dto.ToolResult;
import in.healthconnect.wrapper.ApiResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

// Assistant endpoints: /ask (plain LLM), /tool (run one tool), /handle (the AI agent - full conversation
// that books an appointment using the tools). The caller's auth token is forwarded to the tools, so
// /handle runs as whoever is signed in (a patient token = acts as that patient).
@RestController
@RequestMapping("/api/v1/assistant")
public class AssistantController {

//    private final AssistantChatService chat;
    private final ToolExecutor toolExecutor;
    private final AiAgentService agent;

    public AssistantController(ToolExecutor toolExecutor, AiAgentService agent) {
        this.toolExecutor = toolExecutor;
        this.agent = agent;
    }

    // POST /api/v1/assistant/ask  body: { "question": "your question" }
//    @PostMapping("/ask")
//    public ResponseEntity<ApiResponse<Map<String, String>>> ask(@RequestBody Map<String, String> body) {
//        String reply = chat.ask(body.getOrDefault("question", ""));
//        return ResponseEntity.ok(ApiResponse.success(Map.of("reply", reply), "ok"));
//    }

    // POST /api/v1/assistant/handle  body: { "question": "..." }  header: X-Ai-Session-Id: <conversation id>
    // One agent turn: the LLM books the appointment via tools. The client keeps the returned sessionId for
    // the whole chat (and starts a new one for a new chat). The response carries the turn's token usage.
    @PostMapping("/handle")
    public ResponseEntity<ApiResponse<AgentReply>> handle(
            @RequestBody Map<String, String> body,
            @RequestHeader(value = "X-Ai-Session-Id", required = false) String sessionId) {
        AgentReply reply = agent.handle(sessionId, body.getOrDefault("question", ""));
        return ResponseEntity.ok(ApiResponse.success(reply, "ok"));
    }

    // POST /api/v1/assistant/tool  body: { "name": "find_doctors", "params": { "specialtyId": 1 } }
    // Run one tool through the ToolExecutor gate (to test tools before the new engine uses them).
    @PostMapping("/tool")
    public ResponseEntity<ApiResponse<ToolResult>> tool(@RequestBody ToolCallRequest request) {
        ToolResult result = toolExecutor.execute(request.name(), request.params());
        return ResponseEntity.ok(ApiResponse.success(result, result.ok() ? "ok" : result.message()));
    }
}
