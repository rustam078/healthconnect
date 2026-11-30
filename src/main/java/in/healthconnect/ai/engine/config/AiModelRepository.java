package in.healthconnect.ai.engine.config;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface AiModelRepository extends JpaRepository<AiModel, Integer> {

    // The single model the assistant should use right now (enabled, not deleted).
    Optional<AiModel> findFirstByEnabledTrueAndDeletedFalseOrderByIdAsc();
}
