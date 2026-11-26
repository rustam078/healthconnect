package in.healthconnect.ai.tool;

import in.healthconnect.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

// A tool the assistant can run: a name, what it does, its input/output schema (JSON, for validation +
// docs), and how it runs (handler_type). Kept in the DB so tools are a registry - a flow can reference
// a tool by name. The actual work is a code handler (ToolHandler) found by this name.
@Entity
@Table(name = "ai_tool")
@Getter
@Setter
public class AiTool extends BaseEntity {

    @Column(name = "name", nullable = false, unique = true, length = 100)
    private String name;             // e.g. "find_doctors"

    @Column(name = "description", length = 255)
    private String description;      // what the tool does

    @Column(name = "handler_type", nullable = false, length = 20)
    private String handlerType;      // HTTP (call a REST API, defined here) or CODE (a Spring bean)

    @Column(name = "base_url", length = 255)
    private String baseUrl;          // HTTP tools: API host; null = the core app's default base URL

    @Column(name = "endpoint", length = 255)
    private String endpoint;         // HTTP tools: path, may contain {{input}} placeholders

    @Column(name = "http_method", length = 10)
    private String httpMethod;       // HTTP tools: GET / POST

    @Column(name = "input_schema", columnDefinition = "TEXT")
    private String inputSchema;      // JSON: {required:[...], query:{...}, body:{...}} with {{input}} placeholders

    @Column(name = "output_schema", columnDefinition = "TEXT")
    private String outputSchema;     // JSON: {resultPath:"data.content"} - where the useful data sits

    @Column(name = "enabled", nullable = false)
    private boolean enabled = true;

    @Column(name = "confirm_required", nullable = false)
    private boolean confirmRequired = false;   // write tools: only run after the user has confirmed
}
