package in.healthconnect.ai.flow;

import in.healthconnect.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

// One intent's flow: an ordered list of steps, stored as JSON. The engine reads this and runs the
// steps. Flow lives in the DB (not code) so a new/changed flow is just data - later editable from a UI.
@Entity
@Table(name = "ai_flow")
@Getter
@Setter
public class AiFlow extends BaseEntity {

    @Column(name = "intent_name", nullable = false, unique = true, length = 50)
    private String intentName;        // which intent this flow belongs to

    @Column(name = "definition_json", columnDefinition = "TEXT")
    private String definitionJson;    // { "steps": [ {type, slot/question/tool/inputs/saveAs/message}, ... ] }

    @Column(name = "enabled", nullable = false)
    private boolean enabled = true;
}
