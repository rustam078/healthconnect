package in.healthconnect.ai.intent.flow.config;

import com.fasterxml.jackson.annotation.JsonProperty;
import in.healthconnect.ai.intent.flow.value.DataReference;
import lombok.Getter;
import lombok.Setter;

// SELECT ke options ko chhaanne ki config: field = option ka field, equals = wo value (DataReference)
// jisse match hona chahiye.
@Getter
@Setter
public class FilterConfig {

    private String field;

    @JsonProperty("equals")
    private DataReference equals;
}