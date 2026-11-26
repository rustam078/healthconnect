package in.healthconnect.ai.observe;

import in.healthconnect.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

// One step inside a turn (e.g. CLASSIFY, ROUTE). Every step points back to its run via run_id, with
// what went in and what came out - this is the per-step audit trail that makes a turn traceable.
@Entity
@Table(name = "ai_flow_step")
@Getter
@Setter
public class AiFlowStep extends BaseEntity {

    @Column(name = "run_id", nullable = false)
    private Integer runId;          // which AiFlowRun this step belongs to

    @Column(name = "step_no", nullable = false)
    private int stepNo;             // order within the run (1, 2, ...)

    @Column(name = "step_name", nullable = false, length = 50)
    private String stepName;        // CLASSIFY, ROUTE, ...

    @Column(name = "input_text", columnDefinition = "TEXT")
    private String inputText;       // what this step received

    @Column(name = "output_text", columnDefinition = "TEXT")
    private String outputText;      // what this step produced

    @Column(name = "status", nullable = false, length = 20)
    private String status;          // OK, FAILED
}
