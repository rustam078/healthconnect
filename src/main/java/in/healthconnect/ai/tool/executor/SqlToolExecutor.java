package in.healthconnect.ai.tool.executor;
import in.healthconnect.ai.tool.entity.AiTool;

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

// Runs a SQL tool: the admin's parameterized query (:name params) bound from the inputs. READ-ONLY -
// only a SELECT (or WITH) is allowed and no write keyword may appear, so a tool can never change data.
@Service
public class SqlToolExecutor {

    private static final Set<String> FORBIDDEN = Set.of("insert", "update", "delete", "drop", "alter",
            "truncate", "create", "grant", "revoke", "merge", "replace", "call");

    private final NamedParameterJdbcTemplate jdbc;

    public SqlToolExecutor(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Object run(AiTool tool, Map<String, Object> inputs) {
        String sql = tool.getSqlText();
        ensureReadOnly(sql);
        Map<String, Object> params = new HashMap<>();
        inputs.forEach((key, value) -> {
            if (!key.startsWith("__")) {
                params.put(key, value);
            }
        });
        return jdbc.queryForList(sql, params);
    }

    // Guard: must be a SELECT/WITH query and contain no write keyword.
    private void ensureReadOnly(String sql) {
        if (sql == null || sql.isBlank()) {
            throw new IllegalArgumentException("SQL tool has no query");
        }
        String lower = sql.trim().toLowerCase();
        if (!lower.startsWith("select") && !lower.startsWith("with")) {
            throw new IllegalArgumentException("only SELECT queries are allowed");
        }
        for (String word : FORBIDDEN) {
            if (lower.matches("(?s).*\\b" + word + "\\b.*")) {
                throw new IllegalArgumentException("write keyword not allowed: " + word);
            }
        }
    }
}
