package in.healthconnect.ai.engine.flow;

import in.healthconnect.ai.tool.dto.ToolResult;

import java.util.Map;

/**
 * Clean Phase 3 abstraction over tool execution.
 * Phase 4 will add role/capability guardrails, parameter isolation, and rate limits behind this port.
 */
public interface ToolExecutionPort {

    ToolResult execute(String toolName, Map<String, Object> inputs, boolean confirmed);
}
