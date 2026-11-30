package in.healthconnect.ai.web;

import in.healthconnect.ai.intent.IntentClassifier;
import in.healthconnect.ai.intent.IntentResult;
import in.healthconnect.ai.model.AssistantChatService;
import in.healthconnect.ai.orchestration.AiOrchestrator;
import in.healthconnect.ai.orchestration.HandleRequest;
import in.healthconnect.ai.orchestration.HandledResult;
import in.healthconnect.ai.tool.ToolCallRequest;
import in.healthconnect.ai.tool.ToolExecutor;
import in.healthconnect.ai.tool.ToolResult;
import in.healthconnect.wrapper.ApiResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

// Assistant endpoints: /ask (plain LLM), /intent (detect only), /handle (detect + route to branch).
// Still no real flows/tools yet - those come in later phases.
@RestController
@RequestMapping("/api/v1/assistant")
public class AssistantController {

    private final AssistantChatService chat;
    private final IntentClassifier intentClassifier;
    private final AiOrchestrator orchestrator;
    private final ToolExecutor toolExecutor;

    public AssistantController(AssistantChatService chat, IntentClassifier intentClassifier,
                              AiOrchestrator orchestrator, ToolExecutor toolExecutor) {
        this.chat = chat;
        this.intentClassifier = intentClassifier;
        this.orchestrator = orchestrator;
        this.toolExecutor = toolExecutor;
    }

    // POST /api/v1/assistant/ask  body: { "question": "your question" }
    @PostMapping("/ask")
    public ResponseEntity<ApiResponse<Map<String, String>>> ask(@RequestBody Map<String, String> body) {
        String reply = chat.ask(body.getOrDefault("question", ""));
        return ResponseEntity.ok(ApiResponse.success(Map.of("reply", reply), "ok"));
    }

    // POST /api/v1/assistant/intent  body: { "question": "..." }
    // Phase 2 step-1: detect-only. Returns the intent + the model's raw reply, no action taken.
    @PostMapping("/intent")
    public ResponseEntity<ApiResponse<Map<String, String>>> intent(@RequestBody Map<String, String> body) {
        IntentResult result = intentClassifier.classify(null,body.getOrDefault("question", ""));
        Map<String, String> data = Map.of("intent", result.intent(), "raw", result.rawReply());
        return ResponseEntity.ok(ApiResponse.success(data, "ok"));
    }

    // POST /api/v1/assistant/handle  body: { "question": "..." }  header: X-Ai-Session-Id: <conversation id>
    // classify -> run the intent's flow (or route). One row per session; the client keeps the same
    // X-Ai-Session-Id for the whole chat and starts a new one for a new chat.
    @PostMapping("/handle")
    public ResponseEntity<ApiResponse<Map<String, String>>> handle(
            @RequestBody HandleRequest request,
            @RequestHeader(value = "X-Ai-Session-Id", required = false) String sessionId) {
        String question = request.question() == null ? "" : request.question();
        HandledResult result = orchestrator.handle(question, sessionId);
        Map<String, String> data = Map.of(
                "sessionId", sessionId == null ? "" : sessionId,
                "intent", result.intent() == null ? "" : result.intent(),
                "status", result.status() == null ? "" : result.status(),
                "reply", result.reply() == null ? "" : result.reply());
        return ResponseEntity.ok(ApiResponse.success(data, "ok"));
    }

    // POST /api/v1/assistant/tool  body: { "name": "find_doctors", "params": { "specialty": "Cardiology" } }
    // Step-5: run one tool through the ToolExecutor gate (to test tools before the flow engine uses them).
    @PostMapping("/tool")
    public ResponseEntity<ApiResponse<ToolResult>> tool(@RequestBody ToolCallRequest request) {
        ToolResult result = toolExecutor.execute(request.name(), request.params());
        return ResponseEntity.ok(ApiResponse.success(result, result.ok() ? "ok" : result.message()));
    }
}
