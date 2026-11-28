package app.certeditor.auth;

/**
 * Who is making a request: a signed-in user (web) or an API key. An API key belongs to exactly one
 * workspace and carries a fixed role; a user's role comes from their membership in each workspace.
 */
public record Actor(Long userId, String email, String name, Long apiKeyId, Long apiKeyWorkspaceId, String apiKeyRole) {

    public static Actor user(long id, String email, String name) { return new Actor(id, email, name, null, null, null); }

    public static Actor apiKey(long keyId, long workspaceId, String role, String name) {
        return new Actor(null, null, name, keyId, workspaceId, role);
    }

    public boolean isApiKey() { return apiKeyId != null; }

    public String label() { return isApiKey() ? "api-key:" + apiKeyId + " (" + name + ")" : email; }
}
