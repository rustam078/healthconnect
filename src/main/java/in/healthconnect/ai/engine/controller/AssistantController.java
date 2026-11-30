package in.healthconnect.ai.engine.controller;

import in.healthconnect.ai.engine.service.AssistantChatService;
import in.healthconnect.ai.tool.dto.ToolCallRequest;
import in.healthconnect.ai.tool.executor.ToolExecutor;
import in.healthconnect.ai.tool.dto.ToolResult;
import in.healthconnect.wrapper.ApiResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

// Assistant endpoints kept during the rebuild: /ask (plain LLM) and /tool (run one tool through the gate).
// The conversational engine (detect intent + book) is being rebuilt from scratch, so the old /intent and
// /handle endpoints are gone - they will return in the new AI-driven flow.
@RestController
@RequestMapping("/api/v1/assistant")
public class AssistantController {

    private final AssistantChatService chat;
    private final ToolExecutor toolExecutor;

    public AssistantController(AssistantChatService chat, ToolExecutor toolExecutor) {
        this.chat = chat;
        this.toolExecutor = toolExecutor;
    }

    // POST /api/v1/assistant/ask  body: { "question": "your question" }
    @PostMapping("/ask")
    public ResponseEntity<ApiResponse<Map<String, String>>> ask(@RequestBody Map<String, String> body) {
        String reply = chat.ask(body.getOrDefault("question", ""));
        return ResponseEntity.ok(ApiResponse.success(Map.of("reply", reply), "ok"));
    }

    // POST /api/v1/assistant/tool  body: { "name": "find_doctors", "params": { "specialtyId": 1 } }
    // Run one tool through the ToolExecutor gate (to test tools before the new engine uses them).
    @PostMapping("/tool")
    public ResponseEntity<ApiResponse<ToolResult>> tool(@RequestBody ToolCallRequest request) {
        ToolResult result = toolExecutor.execute(request.name(), request.params());
        return ResponseEntity.ok(ApiResponse.success(result, result.ok() ? "ok" : result.message()));
    }
}
