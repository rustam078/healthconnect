package in.healthconnect.ai.intent.flow;

import java.util.List;

public record RecommendationConfig(
        List<String> basedOn
) {
}