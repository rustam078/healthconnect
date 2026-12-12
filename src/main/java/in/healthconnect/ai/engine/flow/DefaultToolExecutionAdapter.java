package in.healthconnect.ai.engine.flow;

import in.healthconnect.ai.tool.dto.ToolResult;
import in.healthconnect.ai.tool.executor.ToolExecutor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Default adapter bridging {@link ToolExecutionPort} to the existing {@link ToolExecutor}.
 * Never injects {@code __confirmed} unless {@code confirmed == true} from explicit flow confirmation.
 */
@Component
@RequiredArgsConstructor
public class DefaultToolExecutionAdapter implements ToolExecutionPort {

    private final ToolExecutor toolExecutor;

    @Override
    public ToolResult execute(String toolName, Map<String, Object> inputs, boolean confirmed) {
        Map<String, Object> params = new LinkedHashMap<>();
        if (inputs != null) {
            inputs.forEach((k, v) -> {
                if (k != null && !k.startsWith("__")) {
                    params.put(k, v);
                }
            });
        }
        if (confirmed) {
            params.put("__confirmed", "true");
        }
        return toolExecutor.execute(toolName, params);
    }
}
