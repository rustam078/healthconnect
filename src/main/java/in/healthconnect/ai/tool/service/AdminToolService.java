package in.healthconnect.ai.tool.service;
import in.healthconnect.ai.tool.dto.ToolRequest;

import in.healthconnect.ai.support.adapter.TokenOverride;
import in.healthconnect.ai.tool.entity.AiTool;
import in.healthconnect.ai.tool.repository.AiToolRepository;
import in.healthconnect.ai.tool.executor.ToolExecutor;
import in.healthconnect.ai.tool.dto.ToolResult;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

// Admin CRUD for AI tools (API/SQL registry) plus a test run. Thin: load/apply/save; soft-delete.
@Service
public class AdminToolService {

    private final AiToolRepository toolRepository;
    private final ToolExecutor toolExecutor;

    public AdminToolService(AiToolRepository toolRepository, ToolExecutor toolExecutor) {
        this.toolRepository = toolRepository;
        this.toolExecutor = toolExecutor;
    }

    public List<AiTool> findAll() {
        return toolRepository.findAll();
    }

    public AiTool create(ToolRequest request) {
        return toolRepository.save(apply(new AiTool(), request));
    }

    public AiTool update(Integer id, ToolRequest request) {
        return toolRepository.save(apply(get(id), request));
    }

    public void delete(Integer id) {
        AiTool tool = get(id);
        tool.setDeleted(true);
        toolRepository.save(tool);
    }

    // Run the tool once with admin-supplied inputs. An optional "__token" (patient token) makes the
    // tool's HTTP call run as that patient, so patient-scoped tools can be tested from the admin UI.
    public ToolResult test(Integer id, Map<String, Object> inputs) {
        String toolName = get(id).getName();
        Map<String, Object> clean = new HashMap<>(inputs == null ? Map.of() : inputs);
        Object token = clean.remove("__token");
        if (token != null && !token.toString().isBlank()) {
            TokenOverride.set(token.toString());
        }
        try {
            return toolExecutor.execute(toolName, clean);
        } finally {
            TokenOverride.clear();
        }
    }

    private AiTool get(Integer id) {
        return toolRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Tool not found: " + id));
    }

    private AiTool apply(AiTool tool, ToolRequest request) {
        tool.setName(request.name());
        tool.setDescription(request.description());
        tool.setType(request.type());
        tool.setBaseUrl(request.baseUrl());
        tool.setEndpoint(request.endpoint());
        tool.setHttpMethod(request.httpMethod());
        tool.setSqlText(request.sqlText());
        tool.setInputSchema(request.inputSchema());
        tool.setOutputSchema(request.outputSchema());
        tool.setResultPath(request.resultPath());
        tool.setConfirmRequired(request.confirmRequired() != null && request.confirmRequired());
        tool.setEnabled(request.enabled() == null || request.enabled());
        return tool;
    }
}
