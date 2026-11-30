package in.healthconnect.ai.tool.repository;
import in.healthconnect.ai.tool.entity.AiTool;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface AiToolRepository extends JpaRepository<AiTool, Integer> {

    // The enabled tool with this name (soft-deleted rows are auto-hidden by @SQLRestriction).
    Optional<AiTool> findByNameAndEnabledTrue(String name);

    // Does a tool with this name exist (enabled or not)? Used to validate flow step references.
    boolean existsByName(String name);
}
