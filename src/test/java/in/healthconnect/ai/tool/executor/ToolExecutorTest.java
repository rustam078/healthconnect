package in.healthconnect.ai.tool.executor;

import in.healthconnect.ai.tool.dto.ToolResult;
import in.healthconnect.ai.tool.entity.AiTool;
import in.healthconnect.ai.tool.repository.AiToolRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ToolExecutorTest {

    @Mock
    private AiToolRepository toolRepository;
    @Mock
    private HttpToolExecutor httpToolExecutor;
    @Mock
    private SqlToolExecutor sqlToolExecutor;

    private final ObjectMapper mapper = JsonMapper.builder().build();
    private ToolExecutor executor;

    @BeforeEach
    void setup() {
        executor = new ToolExecutor(toolRepository, httpToolExecutor, sqlToolExecutor, mapper);
    }

    private AiTool apiTool(String outputSchema, boolean confirmRequired) {
        AiTool t = new AiTool();
        t.setName("list_appts");
        t.setType("API");
        t.setEnabled(true);
        t.setInputSchema("{\"type\":\"object\",\"properties\":{},\"required\":[]}");
        t.setOutputSchema(outputSchema);
        t.setConfirmRequired(confirmRequired);
        return t;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> firstItem(ToolResult result) {
        return (Map<String, Object>) ((List<?>) result.output()).get(0);
    }

    private Map<String, Object> row() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", 1);
        m.put("doctorName", "Rao");
        m.put("patientId", 9);       // junk - schema me nahi
        m.put("createdAt", "x");     // junk
        return m;
    }

    @Test
    void projectsArrayItemsToOnlySchemaFields() {
        String schema = "{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":"
                + "{\"id\":{\"type\":\"integer\"},\"doctorName\":{\"type\":\"string\"}}}}";
        when(toolRepository.findByNameAndEnabledTrue("list_appts")).thenReturn(Optional.of(apiTool(schema, false)));
        when(httpToolExecutor.run(any(), any())).thenReturn(List.of(row()));

        ToolResult result = executor.execute("list_appts", Map.of());

        assertThat(result.ok()).isTrue();
        assertThat(firstItem(result).keySet()).containsExactlyInAnyOrder("id", "doctorName");   // junk trimmed
    }

    @Test
    void blankSchemaKeepsFullOutput() {
        when(toolRepository.findByNameAndEnabledTrue("list_appts")).thenReturn(Optional.of(apiTool("", false)));
        when(httpToolExecutor.run(any(), any())).thenReturn(List.of(row()));

        ToolResult result = executor.execute("list_appts", Map.of());

        assertThat(firstItem(result).keySet()).contains("id", "doctorName", "patientId", "createdAt");   // no projection
    }

    @Test
    void confirmRequiredToolFailsWithoutConfirmedFlag() {
        lenient().when(httpToolExecutor.run(any(), any())).thenReturn(List.of(row()));
        when(toolRepository.findByNameAndEnabledTrue("list_appts")).thenReturn(Optional.of(apiTool("", true)));

        ToolResult result = executor.execute("list_appts", Map.of());

        assertThat(result.ok()).isFalse();
        assertThat(result.message()).contains("confirmation");
    }

    @Test
    void unknownToolFails() {
        when(toolRepository.findByNameAndEnabledTrue("nope")).thenReturn(Optional.empty());

        ToolResult result = executor.execute("nope", Map.of());

        assertThat(result.ok()).isFalse();
    }
}
