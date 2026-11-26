package in.healthconnect.ai.flow;

import in.healthconnect.ai.observe.AiFlowRun;
import in.healthconnect.ai.support.Placeholders;
import in.healthconnect.ai.tool.ToolExecutor;
import in.healthconnect.ai.tool.ToolResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

// The generic flow engine. It walks an intent's steps (from the DB):
//  ASK     - pause for the user, take their reply as the slot value
//  SUGGEST - run an options tool, let the LLM suggest the best option, confirm with the user, then
//            store the chosen option's id behind the scenes (user only deals in names)
//  TOOL    - run a tool via the gate, save the output into a slot
//  SAY     - set the reply
// State (slots + step) lives on the run, so a flow spans many turns (pause on ASK/SUGGEST, resume
// with the user's next message). Read-only for now (no write/booking yet).
@Service
public class AiFlowEngine {

    private static final Logger log = LoggerFactory.getLogger(AiFlowEngine.class);
    private static final Set<String> YES = Set.of("yes", "y", "haan", "ha", "han", "ok", "okay",
            "confirm", "sahi", "theek", "thik", "correct");

    private final AiFlowRepository flowRepository;
    private final FlowRunStore store;
    private final ToolExecutor toolExecutor;
    private final OptionSuggester optionSuggester;

    public AiFlowEngine(AiFlowRepository flowRepository, FlowRunStore store,
                        ToolExecutor toolExecutor, OptionSuggester optionSuggester) {
        this.flowRepository = flowRepository;
        this.store = store;
        this.toolExecutor = toolExecutor;
        this.optionSuggester = optionSuggester;
    }

    public boolean hasFlow(String intentName) {
        return flowRepository.findByIntentNameAndEnabledTrue(intentName).isPresent();
    }

    public boolean canResume(Integer runId) {
        return runId != null && store.isAwaiting(runId);
    }

    // Begin an intent's flow on a fresh run.
    public FlowResult start(Integer runId, String intentName) {
        AiFlow flow = flowRepository.findByIntentNameAndEnabledTrue(intentName).orElseThrow();
        AiFlowRun run = store.load(runId);
        store.init(run, intentName);
        log.info("[FLOW·ai][run={}] flow start intent={}", runId, intentName);
        return runSteps(run, flow);
    }

    // Continue a paused flow with the user's message, based on what we were waiting for.
    public FlowResult resume(Integer runId, String answer) {
        AiFlowRun run = store.load(runId);
        AiFlow flow = flowRepository.findByIntentNameAndEnabledTrue(run.getIntentName()).orElseThrow();
        Map<String, Object> slots = store.readSlots(run);
        if ("SUGGEST".equals(run.getAwaitingType())) {
            return resumeSuggest(run, flow, slots, answer);
        }
        if (run.getAwaitingSlot() != null) {
            slots.put(run.getAwaitingSlot(), answer);
            log.info("[FLOW·ai][run={}] slot {} = \"{}\"", runId, run.getAwaitingSlot(), answer);
        }
        clearAwaiting(run);
        store.saveSlots(run, slots);
        return runSteps(run, flow);
    }

    // Walk steps from the current position; pause on the first ASK/SUGGEST that still needs input.
    private FlowResult runSteps(AiFlowRun run, AiFlow flow) {
        FlowStep[] steps = store.parseSteps(flow);
        Map<String, Object> slots = store.readSlots(run);
        for (int index = run.getCurrentStep(); index < steps.length; index++) {
            FlowStep step = steps[index];
            if (isFilled(step, slots)) {
                continue;
            }
            if ("ASK".equals(step.type())) {
                return pauseAsk(run, index, step, slots);
            }
            if ("SUGGEST".equals(step.type())) {
                return pauseSuggest(run, index, step, slots);
            }
            if ("TOOL".equals(step.type())) {
                runTool(run, index, step, slots);
            } else if ("SAY".equals(step.type())) {
                slots.put("__reply", Placeholders.fill(step.message(), slots));
            }
        }
        store.complete(run, steps.length, slots);
        String reply = String.valueOf(slots.getOrDefault("__reply", "Done."));
        log.info("[FLOW·ai][run={}] flow completed", run.getId());
        return new FlowResult(run.getId(), run.getIntentName(), "COMPLETED", reply, slots);
    }

    // ASK/SUGGEST are "done" once their target slot is filled.
    private boolean isFilled(FlowStep step, Map<String, Object> slots) {
        boolean waitsForSlot = "ASK".equals(step.type()) || "SUGGEST".equals(step.type());
        return waitsForSlot && slots.containsKey(step.slot());
    }

    private FlowResult pauseAsk(AiFlowRun run, int index, FlowStep step, Map<String, Object> slots) {
        store.pause(run, index, step.slot(), "ASK", slots);
        log.info("[FLOW·ai][run={}] ask {}", run.getId(), step.slot());
        return new FlowResult(run.getId(), run.getIntentName(), "AWAITING", step.question(), null);
    }

    // Prepare a suggestion: get the real options, let the LLM pick one, then pause for confirmation.
    private FlowResult pauseSuggest(AiFlowRun run, int index, FlowStep step, Map<String, Object> slots) {
        List<Map<String, Object>> options = optionsOf(run, index, step);
        String suggested = optionSuggester.pick(String.valueOf(slots.get(step.from())), options, step.labelKey());
        slots.put("suggested", suggested);
        slots.put("__suggestOptions", options);
        slots.put("__suggestSlot", step.slot());
        slots.put("__suggestLabelKey", step.labelKey());
        slots.put("__suggestValueKey", step.valueKey());
        store.pause(run, index, step.slot(), "SUGGEST", slots);
        log.info("[FLOW·ai][run={}] suggest {} -> {}", run.getId(), step.slot(), suggested);
        return new FlowResult(run.getId(), run.getIntentName(), "AWAITING", Placeholders.fill(step.question(), slots), null);
    }

    // The user confirmed ("haan") or named another option; resolve it to the id and store it silently.
    @SuppressWarnings("unchecked")
    private FlowResult resumeSuggest(AiFlowRun run, AiFlow flow, Map<String, Object> slots, String answer) {
        List<Map<String, Object>> options = (List<Map<String, Object>>) slots.get("__suggestOptions");
        String labelKey = String.valueOf(slots.get("__suggestLabelKey"));
        String valueKey = String.valueOf(slots.get("__suggestValueKey"));
        String targetSlot = String.valueOf(slots.get("__suggestSlot"));
        String chosenLabel = isYes(answer) ? String.valueOf(slots.get("suggested")) : answer;
        Object value = matchValue(options, labelKey, valueKey, chosenLabel);
        if (value == null) {
            log.info("[FLOW·ai][run={}] suggest no match for \"{}\"", run.getId(), answer);
            return new FlowResult(run.getId(), run.getIntentName(), "AWAITING",
                    "Ye nahi mila. In me se batayein: " + labelsText(options, labelKey), null);
        }
        slots.put(targetSlot, value);
        cleanupSuggest(slots);
        clearAwaiting(run);
        store.saveSlots(run, slots);
        log.info("[FLOW·ai][run={}] {} = {} ({})", run.getId(), targetSlot, value, chosenLabel);
        return runSteps(run, flow);
    }

    // Run a TOOL step: fill its inputs from slots, call the gate, save the output, audit it.
    private void runTool(AiFlowRun run, int index, FlowStep step, Map<String, Object> slots) {
        Map<String, Object> inputs = resolveInputs(step.inputs(), slots);
        ToolResult result = toolExecutor.execute(step.tool(), inputs);
        store.recordToolStep(run.getId(), index + 1, step.tool(), String.valueOf(inputs), String.valueOf(result.output()));
        slots.put(step.saveAs() != null ? step.saveAs() : step.tool(), result.output());
    }

    // Run the SUGGEST step's options tool and return its rows as a list of maps.
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> optionsOf(AiFlowRun run, int index, FlowStep step) {
        ToolResult result = toolExecutor.execute(step.optionsTool(), Map.of());
        store.recordToolStep(run.getId(), index + 1, step.optionsTool(), "{}", String.valueOf(result.output()));
        if (result.output() instanceof List<?> list) {
            return (List<Map<String, Object>>) list;
        }
        return List.of();
    }

    private Object matchValue(List<Map<String, Object>> options, String labelKey, String valueKey, String label) {
        for (Map<String, Object> option : options) {
            String optionLabel = String.valueOf(option.get(labelKey));
            if (optionLabel.equalsIgnoreCase(label) || optionLabel.toLowerCase().contains(label.toLowerCase())) {
                return option.get(valueKey);
            }
        }
        return null;
    }

    private String labelsText(List<Map<String, Object>> options, String labelKey) {
        return options.stream().map(option -> String.valueOf(option.get(labelKey))).reduce((a, b) -> a + ", " + b).orElse("");
    }

    private boolean isYes(String answer) {
        return answer != null && YES.contains(answer.trim().toLowerCase());
    }

    private void cleanupSuggest(Map<String, Object> slots) {
        slots.keySet().removeIf(key -> key.startsWith("__suggest") || key.equals("suggested"));
    }

    private void clearAwaiting(AiFlowRun run) {
        run.setAwaitingSlot(null);
        run.setAwaitingType(null);
    }

    private Map<String, Object> resolveInputs(Map<String, String> templates, Map<String, Object> slots) {
        Map<String, Object> inputs = new LinkedHashMap<>();
        if (templates != null) {
            templates.forEach((key, template) -> inputs.put(key, Placeholders.fill(template, slots)));
        }
        return inputs;
    }
}
