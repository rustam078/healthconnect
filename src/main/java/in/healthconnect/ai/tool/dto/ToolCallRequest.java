package in.healthconnect.ai.tool.dto;

import java.util.Map;

// Request body for the test endpoint: which tool to run and the inputs to run it with.
public record ToolCallRequest(String name, Map<String, Object> params) {
}
