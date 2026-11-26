package in.healthconnect.ai.intent;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AiIntentRepository extends JpaRepository<AiIntent, Integer> {

    // Enabled intents, in order - the classifier builds its prompt from these.
    // (BaseEntity's @SQLRestriction already hides soft-deleted rows.)
    List<AiIntent> findByEnabledTrueOrderByIdAsc();
}
