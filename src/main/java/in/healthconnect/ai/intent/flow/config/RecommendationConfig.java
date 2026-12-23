package in.healthconnect.ai.intent.flow.config;

import java.util.List;
import java.util.Map;

// SELECT step ki suggestion config. basedOn = kin collected slots se hint banana hai (jaise symptom).
// keywords = optionLabel -> trigger shabd; pehle inse deterministic match hota hai (0 LLM call),
// match na mile tabhi LLM se suggestion maangte hain.
public record RecommendationConfig(
        List<String> basedOn,
        Map<String, List<String>> keywords
) {
    public RecommendationConfig {
        keywords = keywords == null ? Map.of() : keywords;
    }

    public RecommendationConfig(List<String> basedOn) {
        this(basedOn, null);
    }
}
