package in.healthconnect.ai.engine.service;

import in.healthconnect.ai.conversation.dto.ConversationStateView;
import in.healthconnect.ai.conversation.entity.AiConversation;
import in.healthconnect.ai.conversation.entity.FlowExecutionStatus;
import in.healthconnect.ai.conversation.service.AiConversationStateService;
import in.healthconnect.ai.conversation.service.AiConversationStateService.PausedFlow;
import in.healthconnect.ai.conversation.service.AiConversationStateService.ResumedConversationState;
import in.healthconnect.ai.conversation.service.ConversationStore;
import in.healthconnect.ai.engine.dto.AgentReply;
import in.healthconnect.ai.engine.flow.FlowExecutionEngine;
import in.healthconnect.ai.engine.flow.FlowExecutionResult;
import in.healthconnect.ai.engine.interpreter.InterpretationAction;
import in.healthconnect.ai.engine.interpreter.InterpretationResult;
import in.healthconnect.ai.engine.interpreter.InterpreterContextBuilder;
import in.healthconnect.ai.engine.interpreter.MessageInterpreter;
import in.healthconnect.ai.engine.interpreter.MessageInterpreter.InterpretationOutcome;
import in.healthconnect.ai.engine.interpreter.OffFlowRouter;
import in.healthconnect.ai.intent.entity.AgentMode;
import in.healthconnect.ai.intent.entity.AiIntent;
import in.healthconnect.ai.intent.repository.AiIntentRepository;
import in.healthconnect.portal.CurrentUserProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// AssistantTurnService ke churned pause/resume/handoff paths ka guard: agent-follow-up, exit-while-paused,
// handoff==paused resume, aur FLOW->AGENT handoff. Records real banaye, baaki collaborators mock.
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AssistantTurnServiceTest {

    @Mock private InterpreterContextBuilder contextBuilder;
    @Mock private MessageInterpreter messageInterpreter;
    @Mock private OffFlowRouter offFlowRouter;
    @Mock private AiAgentService aiAgentService;
    @Mock private AiIntentRepository intentRepository;
    @Mock private ConversationStore conversationStore;
    @Mock private AiConversationStateService stateService;
    @Mock private FlowExecutionEngine flowExecutionEngine;
    @Mock private CurrentUserProvider currentUserProvider;

    @InjectMocks private AssistantTurnService service;

    private AiConversation conv;

    @BeforeEach
    void setUp() {
        conv = mock(AiConversation.class);
        when(conv.getId()).thenReturn(100);
        when(conv.getSessionId()).thenReturn("s1");
        when(conv.getUserRef()).thenReturn("u1");
        when(conversationStore.openOrStart(any(), any())).thenReturn(conv);
    }

    // Pehle se active AGENT intent par normal follow-up -> seedha agent chale, flow engine ko haath na lage.
    @Test
    void activeAgentFollowUpGoesToAgent() {
        when(stateService.resume(any(), any())).thenReturn(Optional.of(activeState("SYMPTOM_CHECK")));
        when(intentRepository.findByName("SYMPTOM_CHECK")).thenReturn(Optional.of(agentIntent("SYMPTOM_CHECK")));
        when(stateService.peekPausedFlow(any(), any())).thenReturn(Optional.empty());
        when(aiAgentService.runTurn(any(), any(), any(), any())).thenReturn(agentReply("Aapko kaunsi takleef hai?", null));

        AgentReply result = service.handle("s1", "mujhe doctor dikhana hai");

        assertThat(result.reply()).isEqualTo("Aapko kaunsi takleef hai?");
        verify(aiAgentService).runTurn(any(), any(), any(), any());
        verify(flowExecutionEngine, never()).process(any());
        verify(flowExecutionEngine, never()).repromptAfterResume(any(), any());
    }

    // Agent active + booking paused + user "bas" (exit) -> exit nahi, paused booking RESUME ho (re-prompt).
    @Test
    void exitPhraseWhilePausedResumesBooking() {
        when(stateService.resume(any(), any())).thenReturn(Optional.of(activeState("SYMPTOM_CHECK")));
        when(intentRepository.findByName("SYMPTOM_CHECK")).thenReturn(Optional.of(agentIntent("SYMPTOM_CHECK")));
        when(stateService.peekPausedFlow(any(), any())).thenReturn(Optional.of(pausedBooking()));
        ConversationStateView restored = stateView("BOOK_APPOINTMENT");
        when(stateService.resumePausedFlow(any(), any())).thenReturn(restored);
        when(flowExecutionEngine.repromptAfterResume(any(), eq(restored)))
                .thenReturn(reprompt("Booking wapas: date select karein."));

        AgentReply result = service.handle("s1", "bas");

        assertThat(result.reply()).isEqualTo("Booking wapas: date select karein.");
        verify(stateService).resumePausedFlow(eq(100), any());
        verify(flowExecutionEngine).repromptAfterResume(eq("s1"), eq(restored));
        verify(aiAgentService, never()).runTurn(any(), any(), any(), any());
    }

    // Agent handoff target wahi intent jo pehle se paused hai -> naya start nahi, usko RESUME karo.
    @Test
    void agentHandoffToPausedIntentResumesInsteadOfRestart() {
        when(stateService.resume(any(), any())).thenReturn(Optional.of(activeState("SYMPTOM_CHECK")));
        when(intentRepository.findByName("SYMPTOM_CHECK")).thenReturn(Optional.of(agentIntent("SYMPTOM_CHECK")));
        when(stateService.peekPausedFlow(any(), any())).thenReturn(Optional.of(pausedBooking()));
        when(aiAgentService.runTurn(any(), any(), any(), any()))
                .thenReturn(agentReply("book karu?", "BOOK_APPOINTMENT"));
        ConversationStateView restored = stateView("BOOK_APPOINTMENT");
        when(stateService.resumePausedFlow(any(), any())).thenReturn(restored);
        when(flowExecutionEngine.repromptAfterResume(any(), eq(restored)))
                .thenReturn(reprompt("Booking wapas: slot select karein."));

        AgentReply result = service.handle("s1", "book karado");

        assertThat(result.reply()).isEqualTo("Booking wapas: slot select karein.");
        verify(stateService).resumePausedFlow(eq(100), any());
        verify(flowExecutionEngine).repromptAfterResume(eq("s1"), eq(restored));
        verify(stateService, never()).completeFlow(any(), any());
    }

    // Chalu booking FLOW ke beech interpreter ne AGENT intent pe switch maanga -> booking pause + agent chale.
    @Test
    void flowToAgentHandoffPausesBooking() {
        when(stateService.resume(any(), any())).thenReturn(Optional.of(activeState("BOOK_APPOINTMENT")));
        when(intentRepository.findByName("BOOK_APPOINTMENT")).thenReturn(Optional.of(flowIntent("BOOK_APPOINTMENT")));
        when(contextBuilder.buildFromState(any(), any())).thenReturn(null);
        InterpretationResult ir = new InterpretationResult(
                InterpretationAction.SWITCH_INTENT, "SYMPTOM_CHECK", null, null, null, Map.of(), Map.of());
        when(messageInterpreter.interpretDetailed(any(), any()))
                .thenReturn(new InterpretationOutcome(ir, true, null));
        when(intentRepository.findByName("SYMPTOM_CHECK")).thenReturn(Optional.of(agentIntent("SYMPTOM_CHECK")));
        when(aiAgentService.runTurn(any(), any(), any(), any())).thenReturn(agentReply("Aapko kya takleef hai?", null));

        AgentReply result = service.handle("s1", "mujhe fever hai");

        assertThat(result.reply()).isEqualTo("Aapko kya takleef hai?");
        verify(stateService).pauseForAgent(eq(100), any(), eq("SYMPTOM_CHECK"));
        verify(aiAgentService).runTurn(any(), any(), any(), any());
        verify(flowExecutionEngine, never()).process(any());
    }

    // ---- helpers: records real banaye (version-safe), sirf intents mock ----

    private ConversationStateView stateView(String activeIntent) {
        return ConversationStateView.builder()
                .id(1).conversationId(100).activeIntent(activeIntent)
                .collectedSlots(Map.of()).stepOutputs(Map.of()).availableOptions(List.of())
                .confirmationPending(false).pendingConfirmation(Map.of())
                .status(FlowExecutionStatus.ACTIVE).hints(Map.of())
                .build();
    }

    private ResumedConversationState activeState(String activeIntent) {
        return new ResumedConversationState(stateView(activeIntent), null);
    }

    private AiIntent agentIntent(String name) {
        return intentWith(name, AgentMode.AGENT);
    }

    private AiIntent flowIntent(String name) {
        return intentWith(name, AgentMode.FLOW);
    }

    private AiIntent intentWith(String name, AgentMode mode) {
        AiIntent intent = new AiIntent();
        intent.setName(name);
        intent.setMode(mode);
        return intent;
    }

    private PausedFlow pausedBooking() {
        return new PausedFlow("BOOK_APPOINTMENT", 1, null, null, null, null, null, null, null, false, null);
    }

    private AgentReply agentReply(String reply, String handoffIntent) {
        return AgentReply.builder().sessionId("s1").reply(reply).handoffIntent(handoffIntent).build();
    }

    private FlowExecutionResult reprompt(String reply) {
        return FlowExecutionResult.builder().reply(reply).build();
    }
}
