package in.healthconnect.ai.observe;

import in.healthconnect.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

// One assistant turn = one row. Its id is the RUN_ID that ties every step + log line of this turn
// together, so a whole conversation turn can be traced by that single id.
@Entity
@Table(name = "ai_flow_run")
@Getter
@Setter
public class AiFlowRun extends BaseEntity {

    @Column(name = "question", length = 1000)
    private String question;        // what the user asked

    @Column(name = "intent_name", length = 50)
    private String intentName;      // which intent we ended up on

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
}
