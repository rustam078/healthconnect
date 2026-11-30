package in.healthconnect.ai.admin;

// Admin create/update body for a flow. definitionJson holds the steps; enabled null = enabled.
public record FlowRequest(String intentName, String definitionJson, Boolean enabled) {
}
