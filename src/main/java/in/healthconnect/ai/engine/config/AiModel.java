package in.healthconnect.ai.engine.config;

import in.healthconnect.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

// A chat model the assistant can use: a logical name, the OpenAI-compatible endpoint, the model
// id and the API key - all stored in the DB (one row per model). The one enabled row is used.
@Entity
@Table(name = "ai_model")
@Getter
@Setter
public class AiModel extends BaseEntity {

    @Column(name = "name", nullable = false, unique = true, length = 100)
    private String name;          // e.g. "nvidia-free", "openai"

    @Column(name = "provider", length = 50)
    private String provider;      // "openai-compatible"

    @Column(name = "base_url", nullable = false, length = 255)
    private String baseUrl;       // e.g. https://integrate.api.nvidia.com/v1

    @Column(name = "model_name", nullable = false, length = 150)
    private String modelName;     // e.g. meta/llama-3.1-8b-instruct

    @Column(name = "api_key", length = 500)
    private String apiKey;        // the key (DB-stored, per model)

    @Column(name = "enabled", nullable = false)
    private boolean enabled = false;

    @Column(name = "temperature")
    private Double temperature;   // null = provider default; set 0.0 for deterministic, often faster extraction

    @Column(name = "max_tokens")
    private Integer maxTokens;    // null = provider default; cap output to stop a model rambling (lower latency)

    @Column(name = "reasoning")
    private Boolean reasoning;    // false = ask a thinking model to skip its reasoning (faster); null/true = model default
}
