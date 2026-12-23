package in.healthconnect.ai.engine.flow.step;

import in.healthconnect.ai.engine.dto.LlmResponse;
import in.healthconnect.ai.engine.flow.DetailRenderer;
import in.healthconnect.ai.engine.flow.FlowExecutionContext;
import in.healthconnect.ai.engine.flow.FlowStepExecutor;
import in.healthconnect.ai.engine.flow.StepExecutionResult;
import in.healthconnect.ai.engine.interpreter.ExitPhrase;
import in.healthconnect.ai.engine.prompt.AiPrompts;
import in.healthconnect.ai.engine.prompt.ResponseLimits;
import in.healthconnect.ai.engine.service.LlmService;
import in.healthconnect.ai.intent.flow.FlowStep;
import in.healthconnect.ai.intent.flow.StepType;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

/**
 * QA step: ek data context (jaise appointment + consultation) hold karke patient ke sawaalon ka GROUNDED
 * jawab deta hai (general concept LLM se, specific facts sirf data se). Multi-turn: har sawaal ke baad step
 * pe rukta hai; "bas"/"done" pe flow complete. Pehli baar entry pe detail render karta + poochne ko kehta.
 */
@Component
@RequiredArgsConstructor
public class QaStepExecutor implements FlowStepExecutor {

    private static final Logger log = LoggerFactory.getLogger(QaStepExecutor.class);
    private static final String ASK_MORE = "\n\n_Aur kuch poochna ho to poochein, ya **bas** likhein._";

    private final LlmService llmService;
    private final ObjectMapper objectMapper;

    @Override
    public StepType supportedType() {
        return StepType.QA;
    }

    @Override
    public StepExecutionResult execute(FlowExecutionContext context, FlowStep step) {
        String shownKey = "__qa_shown__" + step.id();
        // Pehli baar (TOOL se auto-aaye) -> detail dikhao + poochne ko kaho; us turn ka message (number) ignore.
        if (!Boolean.TRUE.equals(context.getCollectedSlots().get(shownKey))) {
            context.getCollectedSlots().put(shownKey, Boolean.TRUE);
            return StepExecutionResult.waitInput(firstEntryMessage(context, step));
        }
        String message = context.getRawUserMessage() == null ? "" : context.getRawUserMessage().trim();
        if (ExitPhrase.isExit(message)) {
            log.info("[STEP:QA] step={} patient done", step.id());
            return StepExecutionResult.completed("Theek hai! Aur kisi cheez me madad chahiye to batayein. 😊");
        }
        return StepExecutionResult.waitInput(answer(context, message));
    }

    private String firstEntryMessage(FlowExecutionContext context, FlowStep step) {
        String detail = DetailRenderer.render(
                context.getStepOutputs().get(step.fromStep()), step.message(), step.sections());
        String prompt = (step.prompt() != null && !step.prompt().isBlank())
                ? step.prompt()
                : "Is appointment ya prescription ke baare me kuch poochna ho to poochein, ya **bas** likhein.";
        if (detail == null || detail.isBlank()) {
            String empty = (step.emptyMessage() != null && !step.emptyMessage().isBlank())
                    ? step.emptyMessage() : "Is appointment ki consultation abhi record nahi hui.";
            return empty + "\n\n" + prompt;
        }
        return detail + "\n\n" + prompt;
    }

    private String answer(FlowExecutionContext context, String question) {
        String prompt = AiPrompts.QA_GROUNDED
                .replace("{data}", groundingData(context))
                .replace("{question}", question);
        LlmResponse resp = llmService.complete(prompt, List.of(), question, ResponseLimits.GENERAL_ANSWER_TOKENS);
        if (resp != null) {
            context.addTokenUsage(resp.usage());
        }
        String reply = (resp != null && resp.reply() != null && !resp.reply().isBlank())
                ? resp.reply().trim()
                : "Is baare me mere paas jaankari nahi hai. Doctor se confirm karein.";
        return reply + ASK_MORE;
    }

    // Grounding = is flow ke saare step outputs (appointment + consultation) ka JSON.
    private String groundingData(FlowExecutionContext context) {
        try {
            return objectMapper.writeValueAsString(context.getStepOutputs());
        } catch (Exception e) {
            return "{}";
        }
    }
}
