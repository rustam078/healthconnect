package in.healthconnect.ai.flow;

import in.healthconnect.ai.observe.AiFlowRun;
import in.healthconnect.ai.observe.AiFlowRunRepository;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// Reads/writes a flow run's state (slots, current step, status), parses the flow JSON into steps, and
// audits tool steps. Kept separate so the engine stays about *flow logic*, not JDBC/JSON plumbing.
@Service
public class FlowRunStore {

    private static final int MAX_CHAT_TURNS = 30;   // keep the transcript bounded (window for the LLM)

    private final AiFlowRunRepository runRepository;
    private final AiFlowRepository flowRepository;
    private final ObjectMapper objectMapper;
    private final StateContextBuilder stateContextBuilder = new StateContextBuilder();

    public FlowRunStore(AiFlowRunRepository runRepository, AiFlowRepository flowRepository,
                        ObjectMapper objectMapper) {
        this.runRepository = runRepository;
        this.flowRepository = flowRepository;
        this.objectMapper = objectMapper;
    }

    public AiFlowRun load(Integer runId) {
        return runRepository.findById(runId).orElseThrow();
    }

    public boolean isAwaiting(Integer runId) {
        return runRepository.findById(runId).map(run -> "AWAITING".equals(run.getStatus())).orElse(false);
    }

    // Reset a run to the start of a flow.
    public void init(AiFlowRun run, String intentName) {
        run.setIntentName(intentName);
        run.setCurrentStep(0);
        run.setAwaitingSlot(null);
        run.setStatus("STARTED");
        persist(run, new LinkedHashMap<>());
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> readSlots(AiFlowRun run) {
        String json = run.getSlotsJson();
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        return objectMapper.readValue(json, Map.class);
    }

    public void saveSlots(AiFlowRun run, Map<String, Object> slots) {
        persist(run, slots);
    }

    // Pause the flow at a step, waiting for the user. awaitingType says how to read the answer:
    // ASK (take the message as the slot value) or SUGGEST (confirm/pick an option).
    public void pause(AiFlowRun run, int step, String slot, String awaitingType, Map<String, Object> slots) {
        run.setCurrentStep(step);
        run.setAwaitingSlot(slot);
        run.setAwaitingType(awaitingType);
        run.setStatus("AWAITING");
        persist(run, slots);
    }

    // Finish the flow.
    public void complete(AiFlowRun run, int stepCount, Map<String, Object> slots) {
        run.setCurrentStep(stepCount);
        run.setAwaitingSlot(null);
        run.setAwaitingType(null);
        run.setStatus("COMPLETED");
        persist(run, slots);
    }

    // Write the raw slots and the lean, readable state_context, then save. One place so every save traces.
    private void persist(AiFlowRun run, Map<String, Object> slots) {
        run.setSlotsJson(objectMapper.writeValueAsString(slots));
        run.setStateContext(objectMapper.writeValueAsString(buildStateContext(run, slots)));
        runRepository.save(run);
    }

    // Build state_context from the flow's steps + the current slots (empty steps for a non-flow run).
    private Map<String, Object> buildStateContext(AiFlowRun run, Map<String, Object> slots) {
        FlowStep[] steps = run.getIntentName() == null ? new FlowStep[0]
                : flowRepository.findByIntentNameAndEnabledTrue(run.getIntentName())
                        .map(this::parseSteps).orElse(new FlowStep[0]);
        return stateContextBuilder.build(run, steps, slots);
    }

    // The current row id for a conversation, or null (brand-new / no session key).
    public Integer currentRunId(String sessionId) {
        return sessionId == null ? null : runRepository.findFirstBySessionIdOrderByIdDesc(sessionId).map(AiFlowRun::getId).orElse(null);
    }

    // Append this turn's {user, ai} to the conversation transcript, keeping only the last few turns.
    public void appendChat(Integer runId, String user, String ai) {
        if (runId == null) {
            return;
        }
        AiFlowRun run = runRepository.findById(runId).orElse(null);
        if (run == null) {
            return;
        }
        List<Map<String, String>> log = readChat(run);
        log.add(turn(user, ai));
        while (log.size() > MAX_CHAT_TURNS) {
            log.remove(0);
        }
        run.setChatLog(objectMapper.writeValueAsString(log));
        runRepository.save(run);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, String>> readChat(AiFlowRun run) {
        String json = run.getChatLog();
        if (json == null || json.isBlank()) {
            return new ArrayList<>();
        }
        return objectMapper.readValue(json, List.class);
    }

    private Map<String, String> turn(String user, String ai) {
        Map<String, String> entry = new LinkedHashMap<>();
        entry.put("user", user == null ? "" : user);
        entry.put("ai", ai == null ? "" : ai);
        return entry;
    }

    // The prior run's scalar values for the given slot keys (for cross-run memory). Skips big tool
    // outputs (lists/maps). Empty when there is no earlier run in this session.
    @SuppressWarnings("unchecked")
    public Map<String, Object> priorSlots(String sessionId, Integer currentRunId, java.util.Set<String> keys) {
        if (sessionId == null || currentRunId == null || keys.isEmpty()) {
            return new LinkedHashMap<>();
        }
        AiFlowRun prior = runRepository
                .findFirstBySessionIdAndIdLessThanOrderByIdDesc(sessionId, currentRunId).orElse(null);
        if (prior == null) {
            return new LinkedHashMap<>();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        readSlots(prior).forEach((key, value) -> {
            if (keys.contains(key) && value != null && !(value instanceof List) && !(value instanceof Map)) {
                out.put(key, value);
            }
        });
        return out;
    }

    // Parse the flow's JSON into its ordered steps.
    public FlowStep[] parseSteps(AiFlow flow) {
        return objectMapper.treeToValue(objectMapper.readTree(flow.getDefinitionJson()).path("steps"),
                FlowStep[].class);
    }
}
