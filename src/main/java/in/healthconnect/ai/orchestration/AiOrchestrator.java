package in.healthconnect.ai.orchestration;

import in.healthconnect.ai.intent.IntentClassifier;
import in.healthconnect.ai.intent.IntentResult;
import in.healthconnect.ai.intent.IntentRouter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

// The single coordinator for one assistant turn. Step-2: detect the intent, then route to its branch.
// Later this grows into the full flow engine (load flow, fill slots, call tools, confirm, audit).
@Service
public class AiOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(AiOrchestrator.class);

    private final IntentClassifier classifier;
    private final IntentRouter router;

    public AiOrchestrator(IntentClassifier classifier, IntentRouter router) {
        this.classifier = classifier;
        this.router = router;
    }

    // Handle one user message end-to-end. For now: classify -> route to the intent's branch.
    public HandledResult handle(String question) {
        IntentResult detected = classifier.classify(question);
        String reply = router.route(detected.intent(), question);
        log.info("[FLOW·ai][handle] intent={} replied", detected.intent());
        return new HandledResult(detected.intent(), reply);
    }
    // (detected.intent() is now the intent name String, from the ai_intent table.)
}
