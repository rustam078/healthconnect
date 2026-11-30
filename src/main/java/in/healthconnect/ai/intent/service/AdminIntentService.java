package in.healthconnect.ai.intent.service;
import in.healthconnect.ai.intent.dto.IntentRequest;

import in.healthconnect.ai.intent.entity.AiIntent;
import in.healthconnect.ai.intent.repository.AiIntentRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

// Admin CRUD for AI intents. Thin: load/apply/save. Soft-delete via BaseEntity's is_deleted.
@Service
public class AdminIntentService {

    private final AiIntentRepository intentRepository;

    public AdminIntentService(AiIntentRepository intentRepository) {
        this.intentRepository = intentRepository;
    }

    public List<AiIntent> findAll() {
        return intentRepository.findAll();
    }

    public AiIntent create(IntentRequest request) {
        return intentRepository.save(apply(new AiIntent(), request));
    }

    public AiIntent update(Integer id, IntentRequest request) {
        return intentRepository.save(apply(get(id), request));
    }

    public void delete(Integer id) {
        AiIntent intent = get(id);
        intent.setDeleted(true);
        intentRepository.save(intent);
    }

    private AiIntent get(Integer id) {
        return intentRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Intent not found: " + id));
    }

    private AiIntent apply(AiIntent intent, IntentRequest request) {
        intent.setName(request.name());
        intent.setDescription(request.description());
        intent.setEnabled(request.enabled() == null || request.enabled());
        return intent;
    }
}
