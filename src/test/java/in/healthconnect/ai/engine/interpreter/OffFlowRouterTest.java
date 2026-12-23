package in.healthconnect.ai.engine.interpreter;

import in.healthconnect.ai.conversation.dto.TokenUsage;
import in.healthconnect.ai.engine.dto.ChatTurn;
import in.healthconnect.ai.engine.dto.LlmResponse;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.IntentInfo;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.SlotDefinition;
import in.healthconnect.ai.engine.interpreter.OffFlowRouter.OffFlowDecision;
import in.healthconnect.ai.engine.service.LlmService;
import in.healthconnect.ai.intent.flow.value.ValueType;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class OffFlowRouterTest {

    private final JsonMapper mapper = JsonMapper.builder().build();

    private OffFlowRouter routerReturning(String cannedReply) {
        LlmService stubLlm = new LlmService(null) {
            @Override
            public LlmResponse complete(String systemPrompt, List<ChatTurn> history, String userMessage, Integer maxOutputTokens) {
                return new LlmResponse(cannedReply, TokenUsage.none());
            }
        };
        return new OffFlowRouter(stubLlm, mapper);
    }

    private InterpreterContext context() {
        return InterpreterContext.builder()
                .allowedIntents(List.of(
                        new IntentInfo("BOOK_APPOINTMENT", "Book a doctor appointment"),
                        new IntentInfo("GENERAL", "General hospital question")))
                .intentExtractableSlots(Map.of("BOOK_APPOINTMENT",
                        List.of(new SlotDefinition("appointmentReason", ValueType.STRING))))
                .build();
    }

    @Test
    void returnsChatReplyWhenIntentIsNull() {
        OffFlowDecision decision = routerReturning("{\"intent\":null,\"reply\":\"Namaste! Kaise madad karun?\"}")
                .route(context(), List.of(), "hello how are you");
        assertThat(decision.isChat()).isTrue();
        assertThat(decision.reply()).contains("Namaste");
    }

    @Test
    void startsIntentAndKeepsExtractedSlots() {
        OffFlowDecision decision = routerReturning(
                "{\"intent\":\"BOOK_APPOINTMENT\",\"extractedSlots\":{\"appointmentReason\":\"headache\"}}")
                .route(context(), List.of(), "book me an appointment, I have a headache");
        assertThat(decision.isChat()).isFalse();
        assertThat(decision.intent()).isEqualTo("BOOK_APPOINTMENT");
        assertThat(decision.extractedSlots()).containsEntry("appointmentReason", "headache");
    }

    @Test
    void startIntentCapturesHintMentions() {
        OffFlowDecision decision = routerReturning(
                "{\"intent\":\"BOOK_APPOINTMENT\",\"extractedSlots\":{\"date\":\"tomorrow\"},"
                        + "\"mentions\":{\"specialtyId\":\"cardiology\",\"doctorId\":\"Rustam\"}}")
                .route(context(), List.of(), "book cardiology with Dr Rustam tomorrow");
        assertThat(decision.intent()).isEqualTo("BOOK_APPOINTMENT");
        assertThat(decision.extractedSlots()).containsEntry("date", "tomorrow");
        assertThat(decision.mentions())
                .containsEntry("specialtyId", "cardiology")
                .containsEntry("doctorId", "Rustam");
    }

    @Test
    void parsesIntentEvenWhenWrappedInCodeFence() {
        OffFlowDecision decision = routerReturning(
                "```json\n{\"intent\":\"BOOK_APPOINTMENT\",\"extractedSlots\":{},\"mentions\":{}}\n```")
                .route(context(), List.of(), "book me in");
        assertThat(decision.isChat()).isFalse();
        assertThat(decision.intent()).isEqualTo("BOOK_APPOINTMENT");
    }

    @Test
    void truncatedJsonSalvagesReplyWithoutLeakingRawBraces() {
        // Token-cap pe JSON beech "reply" string me kat gaya (closing quote/brace gayab).
        OffFlowDecision decision = routerReturning(
                "{\"intent\":null,\"reply\":\"Paracetamol 500mg subah-raat khane ke baad. Baaki doctor ki salah")
                .route(context(), List.of(), "medicine kya hai");
        assertThat(decision.isChat()).isTrue();
        assertThat(decision.reply()).startsWith("Paracetamol 500mg");
        assertThat(decision.reply()).doesNotContain("\"intent\"").doesNotContain("{");
    }

    @Test
    void hallucinatedIntentFallsBackToChat() {
        OffFlowDecision decision = routerReturning("{\"intent\":\"HACK_INTENT\",\"extractedSlots\":{}}")
                .route(context(), List.of(), "do something weird");
        assertThat(decision.isChat()).isTrue();
    }

    @Test
    void generalCatchAllIsTreatedAsChatNotAnIntent() {
        OffFlowDecision decision = routerReturning("{\"intent\":\"GENERAL\",\"extractedSlots\":{}}")
                .route(context(), List.of(), "what is cardiology");
        assertThat(decision.isChat()).isTrue();
    }

    @Test
    void llmFailureShowsCleanMessageNotParsedGarbage() {
        LlmService failing = new LlmService(null) {
            @Override
            public LlmResponse complete(String systemPrompt, List<ChatTurn> history, String userMessage, Integer maxOutputTokens) {
                return LlmResponse.failed("Assistant abhi busy hai, dobara try karein.");
            }
        };
        OffFlowDecision decision = new OffFlowRouter(failing, mapper)
                .route(context(), List.of(), "mere appointments dikhao");
        assertThat(decision.isChat()).isTrue();
        assertThat(decision.reply()).isEqualTo("Assistant abhi busy hai, dobara try karein.");
    }
}
