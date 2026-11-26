package in.healthconnect.ai.orchestration;

import in.healthconnect.ai.intent.IntentClassifier;
import in.healthconnect.ai.intent.IntentResult;
import in.healthconnect.ai.intent.IntentRouter;
import in.healthconnect.ai.observe.AiRunRecorder;
import in.healthconnect.ai.observe.AiStepRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

// The single coordinator for one assistant turn. It opens a RUN_ID, audits each step (classify,
// route), and puts the RUN_ID in MDC so logs can be tied to this turn. Later this grows into the full
// flow engine (load flow, fill slots, call tools, confirm).
@Service
public class AiOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(AiOrchestrator.class);
    private static final String RUN_ID_KEY = "aiRunId";

    private final IntentClassifier classifier;
    private final IntentRouter router;
    private final AiRunRecorder recorder;

    public AiOrchestrator(IntentClassifier classifier, IntentRouter router, AiRunRecorder recorder) {
        this.classifier = classifier;
        this.router = router;
        this.recorder = recorder;
    }

    // Handle one user message end-to-end: open a run, classify, route, audit each step, close the run.
    public HandledResult handle(String question) {
        Integer runId = recorder.startRun(question);
        MDC.put(RUN_ID_KEY, String.valueOf(runId));
        try {
            log.info("[FLOW·ai][run={}] handling: \"{}\"", runId, question);
            IntentResult detected = classifier.classify(question);
            recorder.recordStep(new AiStepRecord(runId, 1, "CLASSIFY", question,
                    detected.intent() + " | " + detected.rawReply()));
            String reply = router.route(detected.intent(), question);
            recorder.recordStep(new AiStepRecord(runId, 2, "ROUTE", detected.intent(), reply));
            recorder.completeRun(runId, detected.intent());
            log.info("[FLOW·ai][run={}] done intent={}", runId, detected.intent());
            return new HandledResult(runId, detected.intent(), reply);
        } catch (RuntimeException e) {
            recorder.failRun(runId);
            throw e;
        } finally {
            MDC.remove(RUN_ID_KEY);
        }
    }
}
