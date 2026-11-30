package in.healthconnect.ai.flow.model;

import java.util.List;

public record RecommendationConfig(
        List<String> basedOn
) {
}