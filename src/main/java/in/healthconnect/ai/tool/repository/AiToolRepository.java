package in.healthconnect.ai.tool.repository;
import in.healthconnect.ai.tool.entity.AiTool;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface AiToolRepository extends JpaRepository<AiTool, Integer> {

    // The enabled tool with this name (soft-deleted rows are auto-hidden by @SQLRestriction).
    Optional<AiTool> findByNameAndEnabledTrue(String name);

    // Every enabled tool - the catalog the agent shows the LLM in its system prompt.
    List<AiTool> findByEnabledTrue();

    // Does a tool with this name exist (enabled or not)? Used to validate flow step references.
    boolean existsByName(String name);
}
