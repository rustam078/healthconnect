package in.healthconnect.ai.web;

import in.healthconnect.ai.intent.IntentClassifier;
import in.healthconnect.ai.intent.IntentResult;
import in.healthconnect.ai.model.AssistantChatService;
import in.healthconnect.wrapper.ApiResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

// Phase 1: a minimal "ask the LLM" endpoint to learn Spring AI. No tools/intent/memory yet.
@RestController
@RequestMapping("/api/v1/assistant")
public class AssistantController {

    private final AssistantChatService chat;
    private final IntentClassifier intentClassifier;

    public AssistantController(AssistantChatService chat, IntentClassifier intentClassifier) {
        this.chat = chat;
        this.intentClassifier = intentClassifier;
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
        Map<String, String> data = Map.of("intent", result.intent().name(), "raw", result.rawReply());
        return ResponseEntity.ok(ApiResponse.success(data, "ok"));
    }
}
