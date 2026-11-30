package in.healthconnect.ai.tool.dto;

// Admin create/update body for a tool. type = API or SQL. For API: endpoint/httpMethod/baseUrl; for
// SQL: sqlText. input/output are JSON Schema. enabled/confirmRequired null = safe defaults.
public record ToolRequest(String name, String description, String type, String baseUrl, String endpoint,
                          String httpMethod, String sqlText, String inputSchema, String outputSchema,
                          String resultPath, Boolean confirmRequired, Boolean enabled) {
}
