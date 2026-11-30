package in.healthconnect.ai.flow;

import in.healthconnect.ai.observe.AiFlowRun;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// Builds the lean, readable state_context from a flow's steps + the run's slots. Pure (no Spring/DB)
// so it is easy to unit-test. One glance shows: har step ka status/value/source/error, kya missing
// hai, aur abhi kis step/type pe ruke hain. Bada tool output kabhi nahi - sirf chhoti value/summary.
public class StateContextBuilder {

    // The whole turn's state as a map ready to serialise into the state_context column.
    public Map<String, Object> build(AiFlowRun run, FlowStep[] steps, Map<String, Object> slots) {
        Map<String, Object> errors = errorsOf(slots);
        Map<String, Object> sources = sourcesOf(slots);
        List<Map<String, Object>> stepViews = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (FlowStep step : steps) {
            Map<String, Object> view = stepView(step, slots, errors, sources);
            stepViews.add(view);
            if ("PENDING".equals(view.get("status")) && !"SAY".equals(step.type())) {
                missing.add((String) view.get("key"));
            }
        }
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("intent", run.getIntentName());
        context.put("trigger", run.getQuestion());
        context.put("status", run.getStatus());
        context.put("awaiting", awaiting(run));
        context.put("steps", stepViews);
        context.put("missing", missing);
        return context;
    }

    // Where the flow is paused (null when not waiting for the user).
    private Map<String, Object> awaiting(AiFlowRun run) {
        if (run.getAwaitingSlot() == null) {
            return null;
        }
        Map<String, Object> awaiting = new LinkedHashMap<>();
        awaiting.put("key", run.getAwaitingSlot());
        awaiting.put("type", run.getAwaitingType());
        awaiting.put("index", run.getCurrentStep());
        return awaiting;
    }

    // One step's view: FAILED (tool error), DONE (+ value), or PENDING. source = how the value arrived.
    private Map<String, Object> stepView(FlowStep step, Map<String, Object> slots,
                                         Map<String, Object> errors, Map<String, Object> sources) {
        String key = FlowSlots.keyOf(step);
        boolean done = key != null && slots.get(key) != null;
        Object error = key == null ? null : errors.get(key);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("key", key);
        view.put("type", step.type());
        view.put("status", error != null ? "FAILED" : (done ? "DONE" : "PENDING"));
        view.put("value", done ? summarize(slots.get(key)) : null);
        view.put("source", sourceFor(key, step.type(), sources));
        view.put("error", error);
        return view;
    }

    // How the value arrived: the engine-recorded source (prompt/user), else tool for a tool step, else null.
    private Object sourceFor(String key, String type, Map<String, Object> sources) {
        Object source = key == null ? null : sources.get(key);
        if (source != null) {
            return source;
        }
        return "TOOL".equals(type) ? "tool" : null;
    }

    // Tool failure messages the engine recorded under their output key (empty when none).
    @SuppressWarnings("unchecked")
    private Map<String, Object> errorsOf(Map<String, Object> slots) {
        return slots.get("__errors") instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    // Per-slot source the engine recorded: "prompt" (AI pre-filled) or "user" (asked). Empty when none.
    @SuppressWarnings("unchecked")
    private Map<String, Object> sourcesOf(Map<String, Object> slots) {
        return slots.get("__sources") instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    // Keep the value short - a tool's list/map output is summarised, never dumped in full.
    private Object summarize(Object value) {
        if (value instanceof List<?> list) {
            return list.size() + " items";
        }
        if (value instanceof Map<?, ?> map) {
            return "{" + map.size() + " fields}";
        }
        return value;
    }
}
