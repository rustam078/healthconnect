package in.healthconnect.ai.flow.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class FilterConfig {

    private String field;

    @JsonProperty("equals")
    private DataReference equals;
}