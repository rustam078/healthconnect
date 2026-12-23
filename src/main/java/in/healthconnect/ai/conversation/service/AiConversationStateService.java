package in.healthconnect.ai.conversation.service;

import in.healthconnect.ai.conversation.dto.ConversationStateView;
import in.healthconnect.ai.conversation.entity.AiConversation;
import in.healthconnect.ai.conversation.entity.AiConversationState;
import in.healthconnect.ai.conversation.entity.FlowExecutionStatus;
import in.healthconnect.ai.conversation.repository.AiConversationRepository;
import in.healthconnect.ai.conversation.repository.AiConversationStateRepository;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.OptionItem;
import in.healthconnect.ai.intent.entity.AgentMode;
import in.healthconnect.ai.intent.entity.AiIntent;
import in.healthconnect.ai.intent.entity.AiIntentFlow;
import in.healthconnect.ai.intent.flow.FlowDefinition;
import in.healthconnect.ai.intent.flow.FlowDefinitionValidator;
import in.healthconnect.ai.intent.repository.AiIntentFlowRepository;
import in.healthconnect.ai.intent.repository.AiIntentRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Manages persistent structured execution state ({@link AiConversationState}) for conversations.
 * Separate from {@link ConversationStore} (append-only message history).
 */
@Service
@RequiredArgsConstructor
public class AiConversationStateService {

    private static final Logger log = LoggerFactory.getLogger(AiConversationStateService.class);
    private static final String CATCH_ALL_INTENT = "GENERAL";
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };
    private static final TypeReference<List<OptionItem>> OPTION_LIST_TYPE = new TypeReference<>() {
    };

    private final AiConversationRepository conversationRepository;
    private final AiConversationStateRepository stateRepository;
    private final AiIntentRepository intentRepository;
    private final AiIntentFlowRepository flowRepository;
    private final FlowDefinitionValidator flowValidator;
    private final ObjectMapper objectMapper;

    public record ResumedConversationState(ConversationStateView state, FlowDefinition pinnedFlow) {
    }

    // Rukey hue flow ka snapshot - agent chalne tak side me rakha jaata, "bas" pe wapas restore hota.
    public record PausedFlow(
            String activeIntent, Integer flowId, String currentStepId,
            String collectedSlotsJson, String hintsJson, String stepOutputsJson,
            String availableOptionsJson, String selectedOptionJson, String pendingSuggestionJson,
            boolean confirmationPending, String pendingConfirmationJson) {
    }

    @Transactional(readOnly = true)
    public Optional<ConversationStateView> findState(Integer conversationId, String userRef) {
        requireOwnedConversation(conversationId, userRef);
        return stateRepository.findByConversationId(conversationId).map(this::toView);
    }

    @Transactional(readOnly = true)
    public Optional<ResumedConversationState> resume(Integer conversationId, String userRef) {
        requireOwnedConversation(conversationId, userRef);
        Optional<AiConversationState> existing = stateRepository.findByConversationId(conversationId);
        if (existing.isEmpty()) {
            return Optional.empty();
        }
        ConversationStateView view = toView(existing.get());
        FlowDefinition pinnedFlow = null;
        // Sirf FLOW-mode intent ka pinned flow load hota; AGENT-mode active intent ka koi flow nahi.
        if (view.status() == FlowExecutionStatus.ACTIVE
                && view.activeIntent() != null
                && !CATCH_ALL_INTENT.equalsIgnoreCase(view.activeIntent())
                && isFlowModeIntent(view.activeIntent())) {
            pinnedFlow = loadPinnedFlowDefinition(view);
        }
        return Optional.of(new ResumedConversationState(view, pinnedFlow));
    }

    // Conversation apna exact flow sirf flowId se pin karti hai (flowId = PK, unique). Admin beech me naya
    // flow activate kare to bhi in-flight conversation wahi pinned flow chalati rehti - version ki zarurat nahi.
    @Transactional(readOnly = true)
    public FlowDefinition loadPinnedFlowDefinition(ConversationStateView state) {
        if (state == null || state.activeIntent() == null || CATCH_ALL_INTENT.equalsIgnoreCase(state.activeIntent())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Conversation has no active guided flow");
        }
        if (state.flowId() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Missing pinned flow for intent: " + state.activeIntent());
        }
        AiIntentFlow pinned = flowRepository.findById(state.flowId()).orElse(null);
        if (pinned == null || pinned.getIntent() == null
                || !state.activeIntent().equalsIgnoreCase(pinned.getIntent().getName())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Pinned flow " + state.flowId() + " for intent '" + state.activeIntent() + "' is unavailable");
        }
        return flowValidator.validate(pinned.getFlowDefinition());
    }

    @Transactional
    public ConversationStateView startIntent(
            Integer conversationId,
            String userRef,
            String intentName,
            Map<String, Object> initialSlots
    ) {
        requireOwnedConversation(conversationId, userRef);
        AiConversationState state = stateRepository.findByConversationId(conversationId)
                .orElseGet(() -> newIdleEntity(conversationId));

        if (state.getStatus() == FlowExecutionStatus.ACTIVE && state.getActiveIntent() != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Active flow '" + state.getActiveIntent() + "' is already in progress; switch or cancel first");
        }

        return initializeIntentState(state, intentName, initialSlots);
    }

    // Chalu FLOW ko snapshot me rakh ke AGENT intent "active" karo (booking rukta, agent chalta).
    // "bas" pe resumePausedFlow isi snapshot se flow wapas chalu kar deta.
    @Transactional
    public ConversationStateView pauseForAgent(Integer conversationId, String userRef, String agentIntentName) {
        requireOwnedConversation(conversationId, userRef);
        if (agentIntentName == null || agentIntentName.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Intent name is required");
        }
        AiConversationState state = requireState(conversationId);
        PausedFlow snapshot = new PausedFlow(
                state.getActiveIntent(), state.getFlowId(), state.getCurrentStepId(),
                state.getCollectedSlotsJson(), state.getHintsJson(), state.getStepOutputsJson(),
                state.getAvailableOptionsJson(), state.getSelectedOptionJson(), state.getPendingSuggestionJson(),
                state.isConfirmationPending(), state.getPendingConfirmationJson());
        clearFlowMetadata(state);                 // pausedFlowJson ko haath nahi lagata
        state.setPausedFlowJson(writeJson(snapshot));
        state.setActiveIntent(agentIntentName.trim());
        state.setStatus(FlowExecutionStatus.ACTIVE);
        log.info("[STATE] pauseForAgent convId={} pausedIntent={} agent={}",
                conversationId, snapshot.activeIntent(), agentIntentName);
        return toView(stateRepository.save(state));
    }

    // Agent khatam -> rukey hue flow ko wapas chalu karo. Koi paused flow na ho to null (normal exit).
    @Transactional
    public ConversationStateView resumePausedFlow(Integer conversationId, String userRef) {
        requireOwnedConversation(conversationId, userRef);
        AiConversationState state = requireState(conversationId);
        if (state.getPausedFlowJson() == null || state.getPausedFlowJson().isBlank()) {
            return null;
        }
        PausedFlow p = readPausedFlow(state.getPausedFlowJson());
        state.setActiveIntent(p.activeIntent());
        state.setFlowId(p.flowId());
        state.setCurrentStepId(p.currentStepId());
        state.setCollectedSlotsJson(p.collectedSlotsJson());
        state.setHintsJson(p.hintsJson());
        state.setStepOutputsJson(p.stepOutputsJson());
        state.setAvailableOptionsJson(p.availableOptionsJson());
        state.setSelectedOptionJson(p.selectedOptionJson());
        state.setPendingSuggestionJson(p.pendingSuggestionJson());
        state.setConfirmationPending(p.confirmationPending());
        state.setPendingConfirmationJson(p.pendingConfirmationJson());
        state.setPausedFlowJson(null);
        state.setStatus(FlowExecutionStatus.ACTIVE);
        log.info("[STATE] resumePausedFlow convId={} intent={} step={}",
                conversationId, p.activeIntent(), p.currentStepId());
        return toView(stateRepository.save(state));
    }

    // Paused flow ka snapshot padho (agent turn me reminder dikhane ke liye); koi na ho to empty.
    @Transactional(readOnly = true)
    public Optional<PausedFlow> peekPausedFlow(Integer conversationId, String userRef) {
        requireOwnedConversation(conversationId, userRef);
        return stateRepository.findByConversationId(conversationId)
                .map(AiConversationState::getPausedFlowJson)
                .filter(json -> json != null && !json.isBlank())
                .map(this::readPausedFlow);
    }

    private PausedFlow readPausedFlow(String json) {
        try {
            return objectMapper.readValue(json, PausedFlow.class);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Corrupted paused flow JSON", e);
        }
    }

    // AGENT-mode intent "active" mark karo (koi flow nahi) taaki agle turns router ke bajaye agent ko jaayein.
    @Transactional
    public ConversationStateView startAgent(Integer conversationId, String userRef, String intentName) {
        requireOwnedConversation(conversationId, userRef);
        if (intentName == null || intentName.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Intent name is required");
        }
        AiConversationState state = stateRepository.findByConversationId(conversationId)
                .orElseGet(() -> newIdleEntity(conversationId));
        clearFlowMetadata(state);
        state.setActiveIntent(intentName.trim());
        state.setStatus(FlowExecutionStatus.ACTIVE);
        log.info("[STATE] start agent convId={} intent={}", conversationId, intentName);
        return toView(stateRepository.save(state));
    }

    // Is active intent ka mode FLOW hai? (AGENT ho to pinned flow load nahi karna.) Unknown -> FLOW maan lo.
    private boolean isFlowModeIntent(String intentName) {
        return intentRepository.findByName(intentName)
                .map(intent -> intent.getMode() != AgentMode.AGENT)
                .orElse(true);
    }

    @Transactional
    public ConversationStateView switchIntent(
            Integer conversationId,
            String userRef,
            String targetIntentName,
            Map<String, Object> initialSlots
    ) {
        requireOwnedConversation(conversationId, userRef);
        AiConversationState state = stateRepository.findByConversationId(conversationId)
                .orElseGet(() -> newIdleEntity(conversationId));

        if (state.getStatus() == FlowExecutionStatus.ACTIVE
                && state.getActiveIntent() != null
                && state.getActiveIntent().equalsIgnoreCase(targetIntentName)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Conversation is already using intent: " + targetIntentName);
        }

        return initializeIntentState(state, targetIntentName, initialSlots);
    }

    @Transactional
    public ConversationStateView updateCollectedSlots(
            Integer conversationId,
            String userRef,
            Map<String, Object> updates
    ) {
        requireOwnedConversation(conversationId, userRef);
        AiConversationState state = requireState(conversationId);
        requireActive(state);

        Map<String, Object> merged = new LinkedHashMap<>(readMap(state.getCollectedSlotsJson()));
        if (updates != null) {
            updates.forEach((key, val) -> {
                if (key != null && !key.isBlank()) {
                    if (val == null) {
                        merged.remove(key);
                    } else {
                        merged.put(key, val);
                    }
                }
            });
        }
        state.setCollectedSlotsJson(writeJson(merged));
        return toView(stateRepository.save(state));
    }

    // Store the user's up-front SELECT mentions as soft hints, to be resolved when their step is reached.
    @Transactional
    public ConversationStateView recordHints(
            Integer conversationId,
            String userRef,
            Map<String, Object> newHints
    ) {
        requireOwnedConversation(conversationId, userRef);
        AiConversationState state = requireState(conversationId);
        requireActive(state);

        Map<String, Object> merged = new LinkedHashMap<>(readMap(state.getHintsJson()));
        if (newHints != null) {
            newHints.forEach((key, val) -> {
                if (key != null && !key.isBlank() && val != null) {
                    merged.put(key, val);
                }
            });
        }
        state.setHintsJson(merged.isEmpty() ? null : writeJson(merged));
        return toView(stateRepository.save(state));
    }

    // Overwrite the stored hints with exactly this set (so a hint consumed at its step is dropped).
    @Transactional
    public ConversationStateView replaceHints(
            Integer conversationId,
            String userRef,
            Map<String, Object> hints
    ) {
        requireOwnedConversation(conversationId, userRef);
        AiConversationState state = requireState(conversationId);
        state.setHintsJson(hints == null || hints.isEmpty() ? null : writeJson(hints));
        return toView(stateRepository.save(state));
    }

    @Transactional
    public ConversationStateView updateStepState(
            Integer conversationId,
            String userRef,
            String stepId,
            List<OptionItem> availableOptions,
            OptionItem selectedOption,
            OptionItem pendingSuggestion,
            boolean confirmationPending,
            Map<String, Object> pendingConfirmation
    ) {
        return updateStepState(
                conversationId,
                userRef,
                stepId,
                null,
                availableOptions,
                selectedOption,
                pendingSuggestion,
                confirmationPending,
                pendingConfirmation
        );
    }

    @Transactional
    public ConversationStateView updateStepState(
            Integer conversationId,
            String userRef,
            String stepId,
            Map<String, Object> stepOutputUpdates,
            List<OptionItem> availableOptions,
            OptionItem selectedOption,
            OptionItem pendingSuggestion,
            boolean confirmationPending,
            Map<String, Object> pendingConfirmation
    ) {
        requireOwnedConversation(conversationId, userRef);
        AiConversationState state = requireState(conversationId);
        requireActive(state);

        state.setCurrentStepId(stepId);
        if (stepOutputUpdates != null && !stepOutputUpdates.isEmpty()) {
            Map<String, Object> mergedOutputs = new LinkedHashMap<>(readMap(state.getStepOutputsJson()));
            stepOutputUpdates.forEach((k, v) -> {
                if (k != null && !k.isBlank() && v != null) {
                    mergedOutputs.put(k, v);
                }
            });
            state.setStepOutputsJson(writeJson(mergedOutputs));
        }
        state.setAvailableOptionsJson(availableOptions == null || availableOptions.isEmpty() ? null : writeJson(availableOptions));
        state.setSelectedOptionJson(selectedOption == null ? null : writeJson(selectedOption));
        state.setPendingSuggestionJson(pendingSuggestion == null ? null : writeJson(pendingSuggestion));
        state.setConfirmationPending(confirmationPending);
        state.setPendingConfirmationJson(
                confirmationPending && pendingConfirmation != null && !pendingConfirmation.isEmpty()
                        ? writeJson(pendingConfirmation)
                        : null
        );
        return toView(stateRepository.save(state));
    }

    @Transactional
    public ConversationStateView completeFlow(Integer conversationId, String userRef) {
        return finishFlow(conversationId, userRef, FlowExecutionStatus.COMPLETED);
    }

    @Transactional
    public ConversationStateView cancelFlow(Integer conversationId, String userRef) {
        return finishFlow(conversationId, userRef, FlowExecutionStatus.CANCELLED);
    }

    @Transactional
    public ConversationStateView failFlow(Integer conversationId, String userRef) {
        return finishFlow(conversationId, userRef, FlowExecutionStatus.FAILED);
    }

    private ConversationStateView finishFlow(Integer conversationId, String userRef, FlowExecutionStatus terminalStatus) {
        requireOwnedConversation(conversationId, userRef);
        AiConversationState state = requireState(conversationId);
        state.setStatus(terminalStatus);
        state.setCurrentStepId(null);
        state.setAvailableOptionsJson(null);
        state.setPendingSuggestionJson(null);
        state.setConfirmationPending(false);
        state.setPendingConfirmationJson(null);
        log.info("[STATE] finishFlow convId={} intent={} status={}", conversationId, state.getActiveIntent(), terminalStatus);
        return toView(stateRepository.save(state));
    }

    private ConversationStateView initializeIntentState(
            AiConversationState state,
            String intentName,
            Map<String, Object> initialSlots
    ) {
        if (intentName == null || intentName.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Intent name is required");
        }
        AiIntent intent = intentRepository.findByName(intentName.trim())
                .filter(AiIntent::isEnabled)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Unknown or disabled intent: " + intentName));

        // Clear any prior flow state cleanly so old intent-specific slots/options never leak.
        clearFlowMetadata(state);

        if (CATCH_ALL_INTENT.equalsIgnoreCase(intent.getName())) {
            state.setActiveIntent(null);
            state.setStatus(FlowExecutionStatus.IDLE);
            log.info("[STATE] init catch-all GENERAL convId={} status=IDLE", state.getConversationId());
            return toView(stateRepository.save(state));
        }

        AiIntentFlow activeFlow = flowRepository.findFirstByIntent_IdAndActiveTrueOrderByIdDesc(intent.getId())
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "No active flow configured for intent: " + intent.getName()));

        FlowDefinition definition = flowValidator.validate(activeFlow.getFlowDefinition());

        state.setActiveIntent(intent.getName());
        state.setFlowId(activeFlow.getId());
        state.setCurrentStepId(definition.steps().getFirst().id());
        state.setCollectedSlotsJson(initialSlots == null || initialSlots.isEmpty() ? null : writeJson(initialSlots));
        state.setStatus(FlowExecutionStatus.ACTIVE);
        log.info("[STATE] init flow convId={} intent={} flowId={} step={} initialSlotKeys={}",
                state.getConversationId(), state.getActiveIntent(), state.getFlowId(),
                state.getCurrentStepId(),
                initialSlots == null ? List.of() : initialSlots.keySet());
        return toView(stateRepository.save(state));
    }

    private void clearFlowMetadata(AiConversationState state) {
        state.setActiveIntent(null);
        state.setFlowId(null);
        state.setCurrentStepId(null);
        state.setCollectedSlotsJson(null);
        state.setHintsJson(null);
        state.setStepOutputsJson(null);
        state.setAvailableOptionsJson(null);
        state.setSelectedOptionJson(null);
        state.setPendingSuggestionJson(null);
        state.setConfirmationPending(false);
        state.setPendingConfirmationJson(null);
        state.setPausedFlowJson(null);
    }

    private AiConversationState newIdleEntity(Integer conversationId) {
        return AiConversationState.builder()
                .conversationId(conversationId)
                .status(FlowExecutionStatus.IDLE)
                .confirmationPending(false)
                .build();
    }

    private AiConversation requireOwnedConversation(Integer conversationId, String userRef) {
        if (conversationId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "conversationId is required");
        }
        AiConversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Conversation not found: " + conversationId));
        if (!Objects.equals(conversation.getUserRef(), userRef)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Not your conversation");
        }
        return conversation;
    }

    private AiConversationState requireState(Integer conversationId) {
        return stateRepository.findByConversationId(conversationId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Conversation state not found for conversation: " + conversationId));
    }

    private void requireActive(AiConversationState state) {
        if (state.getStatus() != FlowExecutionStatus.ACTIVE) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Conversation flow is not ACTIVE (current status: " + state.getStatus() + ")");
        }
    }

    private ConversationStateView toView(AiConversationState state) {
        return new ConversationStateView(
                state.getId(),
                state.getConversationId(),
                state.getActiveIntent(),
                state.getFlowId(),
                state.getCurrentStepId(),
                readMap(state.getCollectedSlotsJson()),
                readMap(state.getStepOutputsJson()),
                readOptionList(state.getAvailableOptionsJson()),
                readOption(state.getSelectedOptionJson()),
                readOption(state.getPendingSuggestionJson()),
                state.isConfirmationPending(),
                readMap(state.getPendingConfirmationJson()),
                state.getStatus(),
                state.getCreatedAt(),
                state.getUpdatedAt(),
                readMap(state.getHintsJson())
        );
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to serialize state JSON", e);
        }
    }

    private Map<String, Object> readMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(json, MAP_TYPE);
            return parsed == null ? Map.of() : Collections.unmodifiableMap(parsed);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Corrupted state JSON in conversation state", e);
        }
    }

    private List<OptionItem> readOptionList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<OptionItem> parsed = objectMapper.readValue(json, OPTION_LIST_TYPE);
            return parsed == null ? List.of() : List.copyOf(parsed);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Corrupted options JSON in conversation state", e);
        }
    }

    private OptionItem readOption(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, OptionItem.class);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Corrupted option JSON in conversation state", e);
        }
    }
}
