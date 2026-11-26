package in.healthconnect.ai.flow;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface AiFlowRepository extends JpaRepository<AiFlow, Integer> {

    // The enabled flow for an intent (soft-deleted rows auto-hidden by @SQLRestriction).
    Optional<AiFlow> findByIntentNameAndEnabledTrue(String intentName);
}
