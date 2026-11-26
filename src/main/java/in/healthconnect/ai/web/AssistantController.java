package in.healthconnect.ai.web;

import in.healthconnect.ai.intent.IntentClassifier;
import in.healthconnect.ai.intent.IntentResult;
import in.healthconnect.ai.model.AssistantChatService;
import in.healthconnect.ai.orchestration.AiOrchestrator;
import in.healthconnect.ai.orchestration.HandledResult;
import in.healthconnect.wrapper.ApiResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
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

    public AssistantController(AssistantChatService chat, IntentClassifier intentClassifier,
                              AiOrchestrator orchestrator) {
        this.chat = chat;
        this.intentClassifier = intentClassifier;
        this.orchestrator = orchestrator;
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
        IntentResult result = intentClassifier.classify(body.getOrDefault("question", ""));
        Map<String, String> data = Map.of("intent", result.intent(), "raw", result.rawReply());
        return ResponseEntity.ok(ApiResponse.success(data, "ok"));
    }

    // POST /api/v1/assistant/handle  body: { "question": "..." }
    // Phase 2 step-2: classify -> route to that intent's branch -> return intent + reply.
    @PostMapping("/handle")
    public ResponseEntity<ApiResponse<Map<String, String>>> handle(@RequestBody Map<String, String> body) {
        HandledResult result = orchestrator.handle(body.getOrDefault("question", ""));
        Map<String, String> data = Map.of("runId", String.valueOf(result.runId()),
                "intent", result.intent(), "reply", result.reply());
        return ResponseEntity.ok(ApiResponse.success(data, "ok"));
    }
}
