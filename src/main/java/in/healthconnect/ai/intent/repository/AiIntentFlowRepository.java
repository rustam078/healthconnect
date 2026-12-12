package in.healthconnect.ai.intent.repository;
import in.healthconnect.ai.intent.entity.AiIntentFlow;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

// CRUD for the new (typed, versioned) intent flows. The active version per intent is what the engine runs.
public interface AiIntentFlowRepository extends JpaRepository<AiIntentFlow, Integer> {

    List<AiIntentFlow> findByIntent_IdOrderByVersionDesc(Integer intentId);

    Optional<AiIntentFlow> findFirstByIntent_IdAndActiveTrueOrderByVersionDesc(Integer intentId);

    List<AiIntentFlow> findByIntent_IdInAndActiveTrueOrderByVersionDesc(Collection<Integer> intentIds);

    Optional<AiIntentFlow> findFirstByIntent_NameAndVersionOrderByIdDesc(String intentName, Integer version);
}
