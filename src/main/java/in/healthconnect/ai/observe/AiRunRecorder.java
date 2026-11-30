package in.healthconnect.ai.observe;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

// Writes the audit trail: one AiFlowRun per turn. Per-step detail now lives inside state_context
// (steps[] with status/value/error), so there is no separate step table. Auditing is best-effort
// - if a DB write fails here it must NOT break the user's reply, so every method logs and swallows.
@Service
public class AiRunRecorder {

    private static final Logger log = LoggerFactory.getLogger(AiRunRecorder.class);
    private static final String STATUS_STARTED = "STARTED";
    private static final String STATUS_COMPLETED = "COMPLETED";
    private static final String STATUS_FAILED = "FAILED";

    private final AiFlowRunRepository runRepository;

    public AiRunRecorder(AiFlowRunRepository runRepository) {
        this.runRepository = runRepository;
    }

    // Start a turn for this conversation: reuse the session's existing row (keeping its chat_log), or
    // create one keyed by sessionId. Returns the RUN_ID, or null if it could not be saved.
    public AiFlowRun startRun(String sessionId, String question) {
        try {
            AiFlowRun run = existingForSession(sessionId);
            if (run == null || isSealedFlow(run)) {
                // No row yet, or the last one was a finished booking we keep as its own record - start fresh.
                run = new AiFlowRun();
                run.setSessionId(sessionId);
            }
            run.setQuestion(cap(question, 1000));
            run.setStatus(STATUS_STARTED);
            run.setStateContext(basicState(run));   // so state_context is never null (flow runs enrich it later)
            return runRepository.save(run);
        } catch (Exception e) {
            log.warn("[FLOW·ai] could not start run: {}", e.getMessage());
            return null;
        }
    }

    // The session's current row (so a turn reuses it), or null for a brand-new / session-less conversation.
    private AiFlowRun existingForSession(String sessionId) {
        return sessionId == null ? null
                : runRepository.findFirstBySessionIdOrderByIdDesc(sessionId).orElse(null);
    }

    // A finished FLOW run (COMPLETED/FAILED with a step-based state) is kept as its own record: a new turn
    // starts a fresh row instead of overwriting the booking. A general (non-flow) row is reused as before.
    private boolean isSealedFlow(AiFlowRun run) {
        boolean terminal = STATUS_COMPLETED.equals(run.getStatus()) || STATUS_FAILED.equals(run.getStatus());
        return terminal && run.getStateContext() != null && run.getStateContext().contains("\"steps\"");
    }


    // Mark the run finished with its final intent.
    public void completeRun(Integer runId, String intentName) {
        updateStatus(runId, STATUS_COMPLETED, intentName);
    }

    // Mark the run failed (something threw mid-turn).
    public void failRun(Integer runId) {
        updateStatus(runId, STATUS_FAILED, null);
    }

    private void updateStatus(Integer runId, String status, String intentName) {
        if (runId == null) {
            return;
        }
        try {
            AiFlowRun run = runRepository.findById(runId).orElse(null);
            if (run == null) {
                return;
            }
            run.setStatus(status);
            if (intentName != null) {
                run.setIntentName(intentName);
            }
            // Only set the basic state for non-flow runs (a flow run already has a rich state_context).
            if (run.getStateContext() == null || !run.getStateContext().contains("\"steps\"")) {
                run.setStateContext(basicState(run));
            }
            runRepository.save(run);
        } catch (Exception e) {
            log.warn("[FLOW·ai] could not update run {}: {}", runId, e.getMessage());
        }
    }

    // A minimal trace for a run that isn't driving a flow (e.g. GENERAL chat), so state_context is never null.
    private String basicState(AiFlowRun run) {
        String trigger = run.getQuestion() == null ? "" : run.getQuestion().replace("\"", "'");
        String intent = run.getIntentName() == null ? "" : run.getIntentName();
        return "{\"trigger\":\"" + trigger + "\",\"status\":\"" + run.getStatus()
                + "\",\"intent\":\"" + intent + "\"}";
    }

    // Keep text within a column's length.
    private String cap(String text, int max) {
        if (text == null || text.length() <= max) {
            return text;
        }
        return text.substring(0, max);
    }
}
