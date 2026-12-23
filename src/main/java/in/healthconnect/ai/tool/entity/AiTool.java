package in.healthconnect.ai.tool.entity;

import in.healthconnect.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

// A tool the assistant can run, fully defined in the DB (no code for a new tool):
//  type = API  -> call a REST endpoint (url with {name} placeholders; GET = query in url, POST = inputs as body)
//  type = SQL  -> run a read-only parameterized query (sqlText with :name params)
// input_schema / output_schema are standard JSON Schema; result_path says where the useful data sits.
@Entity
@Table(name = "ai_tool")
@Getter
@Setter
public class AiTool extends BaseEntity {

    @Column(name = "name", nullable = false, unique = true, length = 100)
    private String name;

    @Column(name = "description", length = 255)
    private String description;

    @Column(name = "tool_type", nullable = false, length = 10)
    private String type;             // API or SQL

    @Column(name = "base_url", length = 255)
    private String baseUrl;          // API: host; null = this app

    @Column(name = "endpoint", length = 500)
    private String endpoint;         // API: url path + query, with {name} placeholders

    @Column(name = "http_method", length = 10)
    private String httpMethod;       // API: GET / POST

    @Column(name = "sql_text", columnDefinition = "TEXT")
    private String sqlText;          // SQL: the SELECT query, with :name params (read-only)

    @Column(name = "input_schema", columnDefinition = "TEXT")
    private String inputSchema;      // standard JSON Schema (properties + required)

    @Column(name = "output_schema", columnDefinition = "TEXT")
    private String outputSchema;     // JSON Schema: documents the output AND trims it (only these item fields reach the LLM)

    @Column(name = "result_path", length = 100)
    private String resultPath;       // where the useful data sits, e.g. "data" / "data.content"

    @Column(name = "confirm_required", nullable = false)
    private boolean confirmRequired = false;

    @Column(name = "enabled", nullable = false)
    private boolean enabled = true;
}
