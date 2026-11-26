package in.healthconnect.ai.tool;

import java.util.Map;

// The code behind one tool. Each handler is a Spring bean; the ToolRegistry maps its name() to it,
// and the ToolExecutor runs execute() with validated inputs. A new tool = a new handler + a DB row.
public interface ToolHandler {

    // Must equal the ai_tool.name this handler serves.
    String name();

    // Do the work with the given inputs and return the output (the ToolExecutor wraps it in a result).
    Object execute(Map<String, Object> params);
}
