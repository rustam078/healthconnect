package in.healthconnect.ai.observe;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AiFlowStepRepository extends JpaRepository<AiFlowStep, Integer> {

    // All steps of one run, in order - used to read back a turn's full trace.
    List<AiFlowStep> findByRunIdOrderByStepNoAsc(Integer runId);
}
