package in.healthconnect.ai.orchestration;

import in.healthconnect.ai.flow.AiFlowEngine;
import in.healthconnect.ai.flow.FlowResult;
import in.healthconnect.ai.flow.FlowRunStore;
import in.healthconnect.ai.intent.IntentClassifier;
import in.healthconnect.ai.intent.IntentResult;
import in.healthconnect.ai.intent.IntentRouter;
import in.healthconnect.ai.observe.AiFlowRun;
import in.healthconnect.ai.observe.AiRunRecorder;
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
    private final FlowRunStore store;

    public AiOrchestrator(IntentClassifier classifier, IntentRouter router,
                          AiFlowEngine engine, AiRunRecorder recorder, FlowRunStore store) {
        this.classifier = classifier;
        this.router = router;
        this.engine = engine;
        this.recorder = recorder;
        this.store = store;
    }

    // Handle one user message for a conversation (sessionId). If that session's row is paused (AWAITING)
    // we continue its flow; otherwise it's a new turn in the same row. Either way the turn is appended to
    // the conversation transcript.
    public HandledResult handle(String question, String sessionId) {
        Integer runId = store.currentRunId(sessionId);
        HandledResult result = engine.canResume(runId)
                ? resumeTurn(runId, question)
                : handleNew(question, sessionId);
        store.appendChat(result.runId(), question, result.reply());
        return result;
    }

    // Continue the session's paused flow.
    private HandledResult resumeTurn(Integer runId, String question) {
        MDC.put(RUN_ID_KEY, String.valueOf(runId));
        try {
            log.info("[FLOW·ai][run={}] RESUME with \"{}\"", runId, question);
            return toHandled(engine.resume(runId, question));
        } finally {
            MDC.remove(RUN_ID_KEY);
        }
    }

    // A fresh turn: reuse/open the session's row, classify, then run the flow (if any) or the simple router.
    private HandledResult handleNew(String question, String sessionId) {
        AiFlowRun aiflow = recorder.startRun(sessionId, question);
        MDC.put(RUN_ID_KEY, String.valueOf(aiflow.getId()));
        try {
            log.info("[FLOW·ai] NEW turn (session={}, runId={}) \"{}\"", sessionId, aiflow.getId(), question);
            IntentResult detected = classifier.classify(aiflow.getChatLog(), question);
            if (engine.hasFlow(detected.intent())) {
                return toHandled(engine.start(aiflow.getId(), detected.intent(), question));
            }
            String reply = router.route(detected.intent(), question);
            recorder.completeRun(aiflow.getId(), detected.intent());
            return new HandledResult(aiflow.getId(), detected.intent(), "COMPLETED", reply);
        } catch (RuntimeException e) {
            recorder.failRun(aiflow.getId());
            throw e;
        } finally {
            MDC.remove(RUN_ID_KEY);
        }
    }

    private HandledResult toHandled(FlowResult result) {
        return new HandledResult(result.runId(), result.intent(), result.status(), result.reply());
    }
}
