package in.healthconnect.ai.conversation.entity;

import in.healthconnect.ai.intent.entity.AiIntentFlow;
import in.healthconnect.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.SQLDelete;

/**
 * Persistent structured execution state for one {@link AiConversation}.
 * Kept separate from {@link AiConversationMessage} (append-only transcript history).
 */
@Entity
@Table(
        name = "ai_conversation_state",
        uniqueConstraints = @UniqueConstraint(name = "uk_ai_conv_state_conversation", columnNames = "conversation_id"),
        indexes = {
                @Index(name = "idx_ai_conv_state_conv_id", columnList = "conversation_id"),
                @Index(name = "idx_ai_conv_state_status", columnList = "status")
        }
)
@SQLDelete(sql = "UPDATE ai_conversation_state SET is_deleted = true WHERE id = ?")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AiConversationState extends BaseEntity {

    @Column(name = "conversation_id", nullable = false, unique = true)
    private Integer conversationId;

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(
            name = "conversation_id",
            referencedColumnName = "id",
            insertable = false,
            updatable = false,
            foreignKey = @ForeignKey(name = "fk_ai_conv_state_conversation")
    )
    private AiConversation conversation;

    @Column(name = "active_intent", length = 50)
    private String activeIntent;

    @Column(name = "flow_id")
    private Integer flowId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(
            name = "flow_id",
            referencedColumnName = "id",
            insertable = false,
            updatable = false,
            foreignKey = @ForeignKey(name = "fk_ai_conv_state_flow")
    )
    private AiIntentFlow flow;

    @Column(name = "current_step_id", length = 100)
    private String currentStepId;

    @Column(name = "collected_slots_json", columnDefinition = "TEXT")
    private String collectedSlotsJson;

    // Soft free-text values the user named up front for SELECT slots, pending resolution to a real id.
    @Column(name = "hints_json", columnDefinition = "TEXT")
    private String hintsJson;

    @Column(name = "step_outputs_json", columnDefinition = "TEXT")
    private String stepOutputsJson;

    @Column(name = "available_options_json", columnDefinition = "TEXT")
    private String availableOptionsJson;

    @Column(name = "selected_option_json", columnDefinition = "TEXT")
    private String selectedOptionJson;

    @Column(name = "pending_suggestion_json", columnDefinition = "TEXT")
    private String pendingSuggestionJson;

    @Builder.Default
    @Column(name = "confirmation_pending", nullable = false)
    private boolean confirmationPending = false;

    @Column(name = "pending_confirmation_json", columnDefinition = "TEXT")
    private String pendingConfirmationJson;

    // FLOW -> AGENT switch pe rukey hue flow ka snapshot (JSON). "bas" pe isi se flow resume hota hai.
    @Column(name = "paused_flow_json", columnDefinition = "TEXT")
    private String pausedFlowJson;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private FlowExecutionStatus status = FlowExecutionStatus.IDLE;

    @Builder.Default
    @Version
    @Column(name = "opt_lock_version", nullable = false)
    private Long optLockVersion = 0L;
}
