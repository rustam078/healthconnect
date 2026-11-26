package in.healthconnect.ai.orchestration;

import in.healthconnect.ai.flow.AiFlowEngine;
import in.healthconnect.ai.flow.FlowResult;
import in.healthconnect.ai.intent.IntentClassifier;
import in.healthconnect.ai.intent.IntentResult;
import in.healthconnect.ai.intent.IntentRouter;
import in.healthconnect.ai.observe.AiRunRecorder;
import in.healthconnect.ai.observe.AiStepRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

// The single coordinator for one assistant turn. If the message continues a paused flow (runId), it
// resumes that flow. Otherwise it opens a run, classifies the intent, and either runs that intent's
// flow (via the engine) or falls back to the simple router. RUN_ID goes in MDC for log tracing.
@Service
public class AiOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(AiOrchestrator.class);
    private static final String RUN_ID_KEY = "aiRunId";

    private final IntentClassifier classifier;
    private final IntentRouter router;
    private final AiFlowEngine engine;
    private final AiRunRecorder recorder;

    public AiOrchestrator(IntentClassifier classifier, IntentRouter router,
                          AiFlowEngine engine, AiRunRecorder recorder) {
        this.classifier = classifier;
        this.router = router;
        this.engine = engine;
        this.recorder = recorder;
    }

    // Handle one user message. A runId that points to a paused flow continues it; otherwise it's new.
    public HandledResult handle(String question, Integer runId) {
        if (engine.canResume(runId)) {
            MDC.put(RUN_ID_KEY, String.valueOf(runId));
            try {
                return toHandled(engine.resume(runId, question));
            } finally {
                MDC.remove(RUN_ID_KEY);
            }
        }
        return handleNew(question);
    }

    // A fresh turn: open a run, classify, then run the flow (if any) or the simple router.
    private HandledResult handleNew(String question) {
        Integer runId = recorder.startRun(question);
        MDC.put(RUN_ID_KEY, String.valueOf(runId));
        try {
            IntentResult detected = classifier.classify(question);
            recorder.recordStep(new AiStepRecord(runId, 1, "CLASSIFY", question,
                    detected.intent() + " | " + detected.rawReply()));
            if (engine.hasFlow(detected.intent())) {
                return toHandled(engine.start(runId, detected.intent()));
            }
            String reply = router.route(detected.intent(), question);
            recorder.recordStep(new AiStepRecord(runId, 2, "ROUTE", detected.intent(), reply));
            recorder.completeRun(runId, detected.intent());
            return new HandledResult(runId, detected.intent(), "COMPLETED", reply);
        } catch (RuntimeException e) {
            recorder.failRun(runId);
            throw e;
        } finally {
            MDC.remove(RUN_ID_KEY);
        }
    }

    private HandledResult toHandled(FlowResult result) {
        return new HandledResult(result.runId(), result.intent(), result.status(), result.reply());
    }
}
