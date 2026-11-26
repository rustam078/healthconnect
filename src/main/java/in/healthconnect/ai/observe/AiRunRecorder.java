package in.healthconnect.ai.observe;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

// Writes the audit trail: one AiFlowRun per turn and one AiFlowStep per step. Auditing is best-effort
// - if a DB write fails here it must NOT break the user's reply, so every method logs and swallows.
@Service
public class AiRunRecorder {

    private static final Logger log = LoggerFactory.getLogger(AiRunRecorder.class);
    private static final String STATUS_STARTED = "STARTED";
    private static final String STATUS_COMPLETED = "COMPLETED";
    private static final String STATUS_FAILED = "FAILED";

    private final AiFlowRunRepository runRepository;
    private final AiFlowStepRepository stepRepository;

    public AiRunRecorder(AiFlowRunRepository runRepository, AiFlowStepRepository stepRepository) {
        this.runRepository = runRepository;
        this.stepRepository = stepRepository;
    }

    // Open a new run and return its id (the RUN_ID), or null if it could not be saved.
    public Integer startRun(String question) {
        try {
            AiFlowRun run = new AiFlowRun();
            run.setQuestion(cap(question, 1000));
            run.setStatus(STATUS_STARTED);
            return runRepository.save(run).getId();
        } catch (Exception e) {
            log.warn("[FLOW·ai] could not start run: {}", e.getMessage());
            return null;
        }
    }

    // Append one step's audit row. No-op if the run never opened.
    public void recordStep(AiStepRecord record) {
        if (record.runId() == null) {
            return;
        }
        try {
            AiFlowStep step = new AiFlowStep();
            step.setRunId(record.runId());
            step.setStepNo(record.stepNo());
            step.setStepName(record.stepName());
            step.setInputText(record.input());
            step.setOutputText(record.output());
            step.setStatus("OK");
            stepRepository.save(step);
        } catch (Exception e) {
            log.warn("[FLOW·ai] could not record step {}: {}", record.stepName(), e.getMessage());
        }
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
            runRepository.save(run);
        } catch (Exception e) {
            log.warn("[FLOW·ai] could not update run {}: {}", runId, e.getMessage());
        }
    }

    // Keep text within a column's length.
    private String cap(String text, int max) {
        if (text == null || text.length() <= max) {
            return text;
        }
        return text.substring(0, max);
    }
}
