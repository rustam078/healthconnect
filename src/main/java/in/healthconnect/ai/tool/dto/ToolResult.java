package in.healthconnect.ai.tool.dto;

// The outcome of running a tool: ok=true with the output, or ok=false with a message saying why not.
public record ToolResult(boolean ok, Object output, String message) {
}
