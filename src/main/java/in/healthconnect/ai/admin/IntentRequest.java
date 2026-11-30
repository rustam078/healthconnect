package in.healthconnect.ai.admin;

// Admin create/update body for an intent. enabled null = treat as enabled.
public record IntentRequest(String name, String description, Boolean enabled) {
}
