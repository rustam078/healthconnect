package in.healthconnect.ai.engine.flow.step;

import in.healthconnect.ai.engine.flow.FlowExecutionContext;
import in.healthconnect.ai.engine.flow.OptionMatcher;
import in.healthconnect.ai.engine.flow.OptionMatcher.MatchResult;
import in.healthconnect.ai.engine.flow.SchemaFormats;
import in.healthconnect.ai.engine.flow.TemplateRenderer;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.OptionItem;
import in.healthconnect.ai.intent.flow.FlowStep;
import in.healthconnect.ai.intent.flow.StepType;
import in.healthconnect.ai.intent.flow.config.DisplayConfig;
import in.healthconnect.ai.intent.flow.config.FilterConfig;
import in.healthconnect.ai.intent.flow.config.OptionSource;
import in.healthconnect.ai.intent.flow.config.OptionsConfig;
import in.healthconnect.ai.intent.flow.value.ValueType;
import in.healthconnect.ai.tool.entity.AiTool;
import in.healthconnect.ai.tool.repository.AiToolRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Builds the {@link OptionItem} list for a {@link in.healthconnect.ai.intent.flow.StepType#SELECT} step:
 * reads options from {@link OptionSource#STEP_OUTPUT} (a prior TOOL step's saved output) or
 * {@link OptionSource#CONSTANT}, then applies filters, availability narrowing, {@code childrenPath}
 * flattening and display mapping. Split out of {@code SelectStepExecutor} so orchestration (handling
 * selections, suggestions, prompts) stays separate from option construction.
 */
@Component
@RequiredArgsConstructor
public class SelectOptionLoader {

    private static final Logger log = LoggerFactory.getLogger(SelectOptionLoader.class);

    private final OptionMatcher optionMatcher;
    private final AiToolRepository toolRepository;

    // Source (CONSTANT/STEP_OUTPUT) se final options. source missing -> null (config error); data list na ho -> empty.
    public List<OptionItem> load(FlowExecutionContext context, FlowStep step) {
        OptionsConfig cfg = step.options();
        if (cfg == null || cfg.source() == null) {
            return null;
        }

        if (cfg.source() == OptionSource.CONSTANT) {
            return constantOptions(cfg.values());
        }

        // STEP_OUTPUT: pehle chale TOOL step ka saved output padho (dobara tool call nahi).
        Object rawData = context.resolveStepOutput(cfg.step(), cfg.path());

        if (!(rawData instanceof List<?> list)) {
            return List.of();
        }

        List<?> filtered = applyFilter(context, list, step.filter());
        List<?> available = applyAvailabilityFilter(context, filtered, step);
        List<?> items = applyChildrenPath(available, step.childrenPath());
        return toOptionItems(items, step.display(), step.infoFields());
    }

    // SELECT ki match-type: pehle producer tool ke OUTPUT schema se derive karo (time/date "format") -
    // ility-ai jaisa single-source-of-truth. Schema me format na ho to step ka manual valueType (back-compat).
    // Executor bhi hint/keep/selection match ke liye yahi use karta.
    public ValueType matchType(FlowExecutionContext context, FlowStep step) {
        OptionsConfig opts = step.options();
        if (opts != null && opts.step() != null && !opts.step().isBlank()) {
            FlowStep producer = context.findStep(opts.step());
            if (producer != null && producer.tool() != null && !producer.tool().isBlank()) {
                String schema = toolRepository.findByNameAndEnabledTrue(producer.tool())
                        .map(AiTool::getOutputSchema).orElse(null);
                ValueType derived = SchemaFormats.matchType(schema, step.childrenPath());
                if (derived != null) {
                    return derived;
                }
            }
        }
        return step.valueType();
    }

    // User ne kisi child-selected slot ka value pehle hi bol diya (jaise time), aur is step ke har option me
    // us slot ki choices child-list me hon -> sirf wahi options rakho jo wo value dete (jaise 11am free doctors).
    // Koi match na ho to poori list wapas (fallback).
    private List<?> applyAvailabilityFilter(FlowExecutionContext context, List<?> list, FlowStep step) {
        // User ne IS step ka specific option naam se bola (jaise doctor) -> use honour karo, child preference
        // (jaise time) se filter mat karo. Options dekhne ke baad wo change kar sakte hain.
        if (context.peekHint(step.saveAs()) != null) {
            return list;
        }
        FlowStep childStep = findAvailabilitySource(context, step);
        if (childStep == null) {
            return list;
        }
        String hint = String.valueOf(context.peekHint(childStep.saveAs())).trim();
        // match-type loop ke bahar ek baar (schema lookup + DB hit invariant hai) - N+1 se bachne ke liye.
        ValueType childType = matchType(context, childStep);
        List<Object> matching = new ArrayList<>();
        for (Object item : list) {
            Object childRaw = FlowExecutionContext.navigatePath(item, childStep.childrenPath());
            if (childRaw instanceof List<?> childList
                    && optionMatcher.match(hint, toOptionItems(childList, null, null), childType)
                    .outcome() == MatchResult.Outcome.EXACT) {
                matching.add(item);
            }
        }
        if (matching.isEmpty()) {
            return list;
        }
        context.setAvailabilityNote(hint);
        log.info("[STEP:SELECT] step={} filtered options by {}='{}' -> {} match",
                step.id(), childStep.saveAs(), hint, matching.size());
        return matching;
    }

    // A later SELECT step that draws its choices from THIS step's options as a child list and has a pending
    // hint — e.g. select_time (childrenPath "slots", saveAs "startTime") constrains select_doctor.
    private FlowStep findAvailabilitySource(FlowExecutionContext context, FlowStep step) {
        if (context.getFlowDefinition() == null || context.getFlowDefinition().steps() == null) {
            return null;
        }
        for (FlowStep s : context.getFlowDefinition().steps()) {
            if (s.type() == StepType.SELECT
                    && !s.id().equals(step.id())
                    && s.childrenPath() != null && !s.childrenPath().isBlank()
                    && s.saveAs() != null
                    && context.peekHint(s.saveAs()) != null
                    && sameOptionSource(s.options(), step.options())) {
                return s;
            }
        }
        return null;
    }

    private boolean sameOptionSource(OptionsConfig a, OptionsConfig b) {
        if (a == null || b == null || a.source() != b.source()) {
            return false;
        }
        return Objects.equals(a.step(), b.step()) && Objects.equals(a.path(), b.path());
    }

    private List<?> applyFilter(FlowExecutionContext context, List<?> list, FilterConfig filter) {
        if (filter == null || filter.getField() == null || filter.getField().isBlank() || filter.getEquals() == null) {
            return list;
        }
        Object expected = context.resolveDataReference(filter.getEquals());
        if (expected == null) {
            return List.of();
        }
        List<Object> out = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                Object actual = map.get(filter.getField());
                if (actual != null && valuesMatch(actual, expected)) {
                    out.add(item);
                }
            }
        }
        return out;
    }

    private boolean valuesMatch(Object actual, Object expected) {
        if (Objects.equals(actual, expected)) {
            return true;
        }
        return String.valueOf(actual).equals(String.valueOf(expected));
    }

    private List<?> applyChildrenPath(List<?> items, String childrenPath) {
        if (childrenPath == null || childrenPath.isBlank()) {
            return items;
        }
        List<Object> flattened = new ArrayList<>();
        for (Object item : items) {
            Object child = FlowExecutionContext.navigatePath(item, childrenPath);
            if (child instanceof List<?> childList) {
                flattened.addAll(childList);
            } else if (child != null) {
                flattened.add(child);
            }
        }
        return flattened;
    }

    private List<OptionItem> toOptionItems(List<?> items, DisplayConfig display, List<String> infoFields) {
        List<OptionItem> options = new ArrayList<>();
        for (Object item : items) {
            if (item == null) {
                continue;
            }
            if (item instanceof Map<?, ?> map && display != null) {
                Object val = display.valueKey() == null ? null : map.get(display.valueKey());
                String label = optionLabel(display, map, val);
                if (val != null && label != null && !label.isBlank()) {
                    Object nameRaw = display.labelKey() == null ? null : map.get(display.labelKey());
                    String matchText = nameRaw != null ? String.valueOf(nameRaw) : label;
                    options.add(new OptionItem(String.valueOf(val), label, extractInfo(map, infoFields), matchText));
                }
            } else {
                String text = String.valueOf(item).trim();
                if (!text.isEmpty()) {
                    options.add(new OptionItem(text, text));
                }
            }
        }
        return options;
    }

    // Build options from an inline CONSTANT list (each value is both the id and the label).
    private List<OptionItem> constantOptions(List<String> values) {
        if (values == null) {
            return List.of();
        }
        List<OptionItem> out = new ArrayList<>();
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                String text = value.trim();
                out.add(new OptionItem(text, text));
            }
        }
        return out;
    }

    // The shown text for an option: a {field} template when configured, else the labelKey value (else the id).
    private String optionLabel(DisplayConfig display, Map<?, ?> row, Object val) {
        if (display.template() != null && !display.template().isBlank()) {
            return TemplateRenderer.render(display.template(), row);
        }
        Object lbl = display.labelKey() == null ? val : row.get(display.labelKey());
        return lbl == null ? null : String.valueOf(lbl);
    }

    // Project the configured infoFields out of a raw option row (empty when none configured or present).
    private Map<String, Object> extractInfo(Map<?, ?> row, List<String> infoFields) {
        if (infoFields == null || infoFields.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> info = new LinkedHashMap<>();
        for (String field : infoFields) {
            Object val = row.get(field);
            if (val != null) {
                info.put(field, val);
            }
        }
        return info;
    }
}
