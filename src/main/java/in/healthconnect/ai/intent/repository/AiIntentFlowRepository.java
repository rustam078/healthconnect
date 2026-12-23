package in.healthconnect.ai.intent.repository;
import in.healthconnect.ai.intent.entity.AiIntentFlow;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

// CRUD for the typed intent flows. The active flow per intent (newest by id) is what the engine runs;
// a conversation pins its exact flow by id, so flows no longer need a version.
public interface AiIntentFlowRepository extends JpaRepository<AiIntentFlow, Integer> {

    List<AiIntentFlow> findByIntent_IdOrderByIdDesc(Integer intentId);

    Optional<AiIntentFlow> findFirstByIntent_IdAndActiveTrueOrderByIdDesc(Integer intentId);

    List<AiIntentFlow> findByIntent_IdInAndActiveTrueOrderByIdDesc(Collection<Integer> intentIds);
}
