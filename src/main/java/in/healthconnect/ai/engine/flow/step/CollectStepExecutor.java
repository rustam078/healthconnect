package in.healthconnect.ai.engine.flow.step;

import in.healthconnect.ai.engine.flow.FlowExecutionContext;
import in.healthconnect.ai.engine.flow.FlowStepExecutor;
import in.healthconnect.ai.engine.flow.StepExecutionResult;
import in.healthconnect.ai.engine.interpreter.InterpretationAction;
import in.healthconnect.ai.engine.interpreter.InterpretationResult;
import in.healthconnect.ai.intent.flow.FlowStep;
import in.healthconnect.ai.intent.flow.StepType;
import in.healthconnect.ai.intent.flow.value.ValueType;
import in.healthconnect.ai.support.DateResolver;
import in.healthconnect.ai.support.TimeResolver;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Executes {@link StepType#COLLECT} steps: validates/normalizes typed patient input
 * (using {@link DateResolver} for {@link ValueType#DATE}) and advances only when valid.
 */
@Component
@RequiredArgsConstructor
public class CollectStepExecutor implements FlowStepExecutor {

    private static final Logger log = LoggerFactory.getLogger(CollectStepExecutor.class);
    private final DateResolver dateResolver;
    private final TimeResolver timeResolver;

    @Override
    public StepType supportedType() {
        return StepType.COLLECT;
    }

    @Override
    public StepExecutionResult execute(FlowExecutionContext context, FlowStep step) {
        String slot = step.slot();
        if (slot == null || slot.isBlank()) {
            return StepExecutionResult.failed("Flow configuration error.", "COLLECT step missing slot: " + step.id());
        }

        InterpretationResult interp = context.getInterpretation();
        if (interp != null && (interp.action() == InterpretationAction.PROVIDE_INPUT
                || interp.action() == InterpretationAction.CHANGE_VALUE)
                && slot.equals(interp.slot())) {
            context.consumeTurnInterpretation();
            return tryAcceptValue(context, step, slot, interp.value());
        }

        if (context.getCollectedSlots().containsKey(slot)) {
            Object existing = context.getCollectedSlots().get(slot);
            StepExecutionResult existingCheck = tryAcceptValue(context, step, slot, existing);
            if (existingCheck.status() == StepExecutionResult.Status.CONTINUE) {
                return existingCheck;
            }
            context.getCollectedSlots().remove(slot);
            return existingCheck;
        }

        String prompt = pickPrompt(step);
        boolean hasPrompt = prompt != null && !prompt.isBlank();
        if (Boolean.FALSE.equals(step.required()) && !hasPrompt) {
            return StepExecutionResult.nextStep();
        }
        return StepExecutionResult.waitInput(hasPrompt ? prompt : "Please provide " + slot + ".");
    }

    // One of the step's prompt variants chosen at random (so repeated asks feel varied), else its prompt.
    private String pickPrompt(FlowStep step) {
        List<String> variants = step.prompts();
        if (variants != null && !variants.isEmpty()) {
            return variants.get(ThreadLocalRandom.current().nextInt(variants.size()));
        }
        return step.prompt();
    }

    private StepExecutionResult tryAcceptValue(
            FlowExecutionContext context,
            FlowStep step,
            String slot,
            Object rawValue
    ) {
        ConversionResult converted = convert(step.valueType(), rawValue);
        if (!converted.valid()) {
            log.info("[STEP:COLLECT] step={} slot={} invalid reason={}", step.id(), slot, converted.errorMessage());
            String basePrompt = pickPrompt(step);
            if (basePrompt == null || basePrompt.isBlank()) {
                basePrompt = "Please provide a valid value for " + slot + ".";
            }
            return StepExecutionResult.waitInput(converted.errorMessage() + " " + basePrompt);
        }
        context.getCollectedSlots().put(slot, converted.value());
        log.info("[STEP:COLLECT] step={} slot={} type={} accepted", step.id(), slot, step.valueType());
        return StepExecutionResult.nextStep();
    }

    private ConversionResult convert(ValueType type, Object raw) {
        if (raw == null) {
            return ConversionResult.invalid("A value is required.");
        }
        ValueType effectiveType = type == null ? ValueType.STRING : type;
        return switch (effectiveType) {
            case STRING -> {
                String text = String.valueOf(raw).trim();
                yield text.isEmpty()
                        ? ConversionResult.invalid("Please provide a non-empty text value.")
                        : ConversionResult.ok(text);
            }
            case INTEGER -> convertInteger(raw);
            case DECIMAL -> convertDecimal(raw);
            case BOOLEAN -> convertBoolean(raw);
            case DATE -> convertDate(raw);
            case TIME -> convertTime(raw);
        };
    }

    private ConversionResult convertInteger(Object raw) {
        if (raw instanceof Integer i) {
            return ConversionResult.ok(i);
        }
        if (raw instanceof Number n) {
            long l = n.longValue();
            if (l < Integer.MIN_VALUE || l > Integer.MAX_VALUE) {
                return ConversionResult.invalid("Please provide a valid whole number.");
            }
            return ConversionResult.ok((int) l);
        }
        try {
            return ConversionResult.ok(Integer.parseInt(String.valueOf(raw).trim()));
        } catch (NumberFormatException e) {
            return ConversionResult.invalid("Please provide a valid whole number.");
        }
    }

    private ConversionResult convertDecimal(Object raw) {
        if (raw instanceof BigDecimal bd) {
            return ConversionResult.ok(bd);
        }
        if (raw instanceof Number n) {
            return ConversionResult.ok(new BigDecimal(n.toString()));
        }
        try {
            return ConversionResult.ok(new BigDecimal(String.valueOf(raw).trim()));
        } catch (NumberFormatException e) {
            return ConversionResult.invalid("Please provide a valid decimal number.");
        }
    }

    private ConversionResult convertBoolean(Object raw) {
        if (raw instanceof Boolean b) {
            return ConversionResult.ok(b);
        }
        String text = String.valueOf(raw).trim().toLowerCase(Locale.ENGLISH);
        if ("true".equals(text) || "yes".equals(text) || "1".equals(text)) {
            return ConversionResult.ok(Boolean.TRUE);
        }
        if ("false".equals(text) || "no".equals(text) || "0".equals(text)) {
            return ConversionResult.ok(Boolean.FALSE);
        }
        return ConversionResult.invalid("Please answer yes or no.");
    }

    private ConversionResult convertDate(Object raw) {
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) {
            return ConversionResult.invalid("Please provide a valid date.");
        }
        String normalized = dateResolver.resolve(text);
        if (normalized == null || normalized.isBlank()) {
            return ConversionResult.invalid("I could not understand that date.");
        }
        try {
            LocalDate.parse(normalized);
            return ConversionResult.ok(normalized);
        } catch (Exception e) {
            return ConversionResult.invalid("I could not understand that date.");
        }
    }

    private ConversionResult convertTime(Object raw) {
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) {
            return ConversionResult.invalid("Please provide a valid time.");
        }
        String normalized = timeResolver.resolve(text);
        if (normalized == null || normalized.isBlank()) {
            return ConversionResult.invalid("I could not understand that time.");
        }
        return ConversionResult.ok(normalized);
    }

    private record ConversionResult(boolean valid, Object value, String errorMessage) {
        static ConversionResult ok(Object value) {
            return new ConversionResult(true, value, null);
        }

        static ConversionResult invalid(String message) {
            return new ConversionResult(false, null, message);
        }
    }
}
