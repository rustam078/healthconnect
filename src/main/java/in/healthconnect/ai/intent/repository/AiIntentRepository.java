package in.healthconnect.ai.intent.repository;
import in.healthconnect.ai.intent.entity.AiIntent;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface AiIntentRepository extends JpaRepository<AiIntent, Integer> {

    // Enabled intents, in order - the classifier builds its prompt from these.
    // (BaseEntity's @SQLRestriction already hides soft-deleted rows.)
    List<AiIntent> findByEnabledTrueOrderByIdAsc();

    // Link a flow to its intent by the name carried in the flow JSON (name is unique).
    Optional<AiIntent> findByName(String name);
}
