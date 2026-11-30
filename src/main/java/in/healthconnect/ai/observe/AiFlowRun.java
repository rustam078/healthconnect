package in.healthconnect.ai.observe;

import in.healthconnect.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

// One conversation = one row (keyed by session_id), updated every turn - not a new row per turn.
// Its id is the RUN_ID that ties this turn's logs together; state_context holds the live flow state
// and chat_log the running transcript.
@Entity
@Table(name = "ai_session")
@Getter
@Setter
public class AiFlowRun extends BaseEntity {

    @Column(name = "session_id", length = 64)
    private String sessionId;       // conversation key (one row per session; FE sends it each turn)

    @Column(name = "question", length = 1000)
    private String question;        // what the user asked (this turn's trigger)

    @Column(name = "intent_name", length = 50)
    private String intentName;      // which intent we ended up on

    @Column(name = "chat_log", columnDefinition = "TEXT")
    private String chatLog;         // running transcript: [{user, ai}, ...] (windowed)

    @Column(name = "status", nullable = false, length = 20)
    private String status;          // STARTED, AWAITING, COMPLETED, FAILED

    // --- flow state (only used when the run is driving a flow) ---

    @Column(name = "slots_json", columnDefinition = "TEXT")
    private String slotsJson;       // the slots filled so far, as JSON (resume reads/writes this)

    @Column(name = "current_step", nullable = false)
    private int currentStep = 0;    // which step index the flow is on

    @Column(name = "awaiting_slot", length = 50)
    private String awaitingSlot;    // if AWAITING, the slot whose answer we are waiting for

    @Column(name = "awaiting_type", length = 20)
    private String awaitingType;    // how to read the answer: ASK (take as-is) or SUGGEST (confirm/pick)

    @Column(name = "state_context", columnDefinition = "TEXT")
    private String stateContext;    // lean, readable state: steps[] (status/value/source/error), awaiting, missing
}
