package in.healthconnect.ai.engine.controller;

import in.healthconnect.ai.engine.dto.AgentReply;
import in.healthconnect.ai.engine.service.AssistantTurnService;
import in.healthconnect.ai.tool.dto.ToolCallRequest;
import in.healthconnect.ai.tool.dto.ToolResult;
import in.healthconnect.ai.tool.executor.ToolExecutor;
import in.healthconnect.wrapper.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

// Assistant ke HTTP endpoints: /handle (ek chat turn — asli orchestration AssistantTurnService me hai)
// aur /tool (ek tool seedha chalana). Controller patla: bas request lo, service ko do, response wrap karo.
@RestController
@RequestMapping("/api/v1/assistant")
@RequiredArgsConstructor
public class AssistantController {

    private final ToolExecutor toolExecutor;
    private final AssistantTurnService turnService;

    @PostMapping("/handle")
    public ResponseEntity<ApiResponse<AgentReply>> handle(
            @RequestBody Map<String, String> body,
            @RequestHeader(value = "X-Ai-Session-Id", required = false) String sessionId) {
        String question = body == null ? "" : body.getOrDefault("question", "");
        AgentReply reply = turnService.handle(sessionId, question);
        return ResponseEntity.ok(ApiResponse.success(reply, "ok"));
    }

    @PostMapping("/tool")
    public ResponseEntity<ApiResponse<ToolResult>> tool(@RequestBody ToolCallRequest request) {
        ToolResult result = toolExecutor.execute(request.name(), request.params());
        return ResponseEntity.ok(ApiResponse.success(result, result.ok() ? "ok" : result.message()));
    }
}
