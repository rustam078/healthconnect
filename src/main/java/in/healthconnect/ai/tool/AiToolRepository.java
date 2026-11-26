package in.healthconnect.ai.tool;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface AiToolRepository extends JpaRepository<AiTool, Integer> {

    // The enabled tool with this name (soft-deleted rows are auto-hidden by @SQLRestriction).
    Optional<AiTool> findByNameAndEnabledTrue(String name);
}
