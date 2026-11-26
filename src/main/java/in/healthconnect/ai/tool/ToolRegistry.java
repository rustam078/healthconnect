package in.healthconnect.ai.tool;

import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

// Finds a tool's code handler by name. Spring injects every ToolHandler bean into the list; we index
// them by name() once. Adding a new tool handler bean makes it available here automatically.
@Service
public class ToolRegistry {

    private final Map<String, ToolHandler> handlersByName;

    public ToolRegistry(List<ToolHandler> toolHandlers) {
        Map<String, ToolHandler> map = new HashMap<>();
        for (ToolHandler handler : toolHandlers) {
            map.put(handler.name(), handler);
        }
        this.handlersByName = map;
    }

    // The handler for this tool name, or null if none is registered.
    public ToolHandler find(String name) {
        return handlersByName.get(name);
    }
}
