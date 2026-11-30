package in.healthconnect.ai.observe;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface AiFlowRunRepository extends JpaRepository<AiFlowRun, Integer> {

    // The current row for a conversation (we keep one row per session and update it).
    Optional<AiFlowRun> findFirstBySessionIdOrderByIdDesc(String sessionId);

    // The row just BEFORE the current one in the same session - the prior run, for cross-run memory.
    Optional<AiFlowRun> findFirstBySessionIdAndIdLessThanOrderByIdDesc(String sessionId, Integer id);
}
