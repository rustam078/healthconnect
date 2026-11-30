package in.healthconnect.ai.intent.entity;

import in.healthconnect.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

// One intent the assistant can recognise: a key (name) + what it means (description). Kept in the DB
// so new intents can be added/enabled from data - no recompile. The description feeds the classifier
// prompt. (The branch/flow that runs for an intent is still code - label here, behaviour in code.)
@Entity
@Table(name = "ai_intent")
@Getter
@Setter
public class AiIntent extends BaseEntity {

    @Column(name = "name", nullable = false, unique = true, length = 50)
    private String name;          // e.g. "BOOK_APPOINTMENT"

    @Column(name = "description", nullable = false, length = 255)
    private String description;    // what the user wants in this intent

    @Column(name = "enabled", nullable = false)
    private boolean enabled = true;
}
