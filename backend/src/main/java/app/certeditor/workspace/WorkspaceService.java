package app.certeditor.workspace;

import app.certeditor.auth.Actor;
import app.certeditor.auth.AuthService;
import app.certeditor.auth.Mailer;
import app.certeditor.common.ApiException;
import app.certeditor.common.Audit;
import app.certeditor.common.Json;
import app.certeditor.common.Times;
import app.certeditor.common.Tokens;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@Service
public class WorkspaceService {
    private static final long INVITE_TTL_SECONDS = 7 * 86400L;
    private static final Pattern COLOR = Pattern.compile("^#[0-9a-fA-F]{6}$");

    private final JdbcTemplate jdbc;
    private final Mailer mailer;
    private final Audit audit;
    private final String publicUrl;

    public WorkspaceService(JdbcTemplate jdbc, Mailer mailer, Audit audit, @Value("${app.public-url}") String publicUrl) {
        this.jdbc = jdbc;
        this.mailer = mailer;
        this.audit = audit;
        this.publicUrl = publicUrl.replaceAll("/+$", "");
    }

    // ------------------------------------------------------------------ workspaces

    public List<Map<String, Object>> forUser(long userId) {
        return jdbc.queryForList("SELECT w.id, w.name, m.role FROM memberships m JOIN workspaces w ON w.id = m.workspace_id "
                + "WHERE m.user_id = ? ORDER BY w.name", userId);
    }

    @Transactional
    public Map<String, Object> create(Actor actor, String name) {
        if (actor.isApiKey()) throw ApiException.forbidden("API keys cannot create workspaces.");
        String n = name == null ? "" : name.trim();
        if (n.isEmpty() || n.length() > 120) throw ApiException.invalid("Give the workspace a name (up to 120 characters).", Map.of("name", "required"));
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(c -> {
            PreparedStatement ps = c.prepareStatement("INSERT INTO workspaces (name, settings, created_by, created_at) VALUES (?,?,?,?)",
                    new String[]{"id"});
            ps.setString(1, n);
            ps.setString(2, Json.write(defaultSettings(n)));
            ps.setLong(3, actor.userId());
            ps.setTimestamp(4, Times.now());
            return ps;
        }, keys);
        long id = keys.getKey().longValue();
        jdbc.update("INSERT INTO memberships (workspace_id, user_id, role, created_at) VALUES (?,?,?,?)", id, actor.userId(), "OWNER", Times.now());
        audit.log(id, actor, "workspace.create", "workspace:" + id, n);
        return Map.of("id", id, "name", n, "role", "OWNER");
    }

    public static final List<String> SECTIONS = List.of("branding", "numbering", "verification", "approval", "delivery");
    public static final String DEFAULT_SUBJECT = "Your certificate from {{org}}";
    public static final String DEFAULT_MESSAGE = "Dear {{name}},\n\nPlease find attached your certificate {{certificateNo}} ({{certificateType}}).\n"
            + "Anyone can check that it is genuine at {{verifyUrl}}\n\nRegards,\n{{org}}";

    static Map<String, Object> defaultSettings(String name) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("branding", new LinkedHashMap<>(Map.of("orgName", name, "primaryColor", "#1f3a93", "address", "", "website", "", "email", "", "phone", "")));
        s.put("numbering", new LinkedHashMap<>(Map.of("prefix", "CERT-", "includeYear", true, "padding", 5)));
        s.put("verification", new LinkedHashMap<>(Map.of("enabled", true, "showRecipientName", true, "showIssueDate", true, "showTemplateName", true)));
        s.put("approval", new LinkedHashMap<>(Map.of("requireForBatches", false)));
        s.put("delivery", new LinkedHashMap<>(Map.of("subject", DEFAULT_SUBJECT, "message", DEFAULT_MESSAGE, "attachPdf", true)));
        return s;
    }

    /** Settings with defaults filled in for any key an older workspace does not have yet. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> settings(long workspaceId) {
        Map<String, Object> row = jdbc.queryForMap("SELECT name, settings, logo_asset_id FROM workspaces WHERE id = ?", workspaceId);
        Map<String, Object> stored = Json.map((String) row.get("settings"));
        Map<String, Object> merged = defaultSettings((String) row.get("name"));
        for (String section : SECTIONS) {
            if (stored.get(section) instanceof Map<?, ?> m) ((Map<String, Object>) merged.get(section)).putAll((Map<String, Object>) m);
        }
        merged.put("name", row.get("name"));
        merged.put("logoAssetId", row.get("logo_asset_id"));
        return merged;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> updateSettings(Actor actor, long workspaceId, Map<String, Object> input) {
        Map<String, Object> cur = settings(workspaceId);
        String name = input.get("name") instanceof String s && !s.isBlank() ? s.trim() : (String) cur.get("name");
        if (name.length() > 120) throw ApiException.invalid("The workspace name is too long.", Map.of("name", "too_long"));
        Map<String, Object> next = new LinkedHashMap<>();
        for (String section : SECTIONS) {
            Map<String, Object> merged = new LinkedHashMap<>((Map<String, Object>) cur.get(section));
            if (input.get(section) instanceof Map<?, ?> m) {
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    if (merged.containsKey(String.valueOf(e.getKey()))) merged.put(String.valueOf(e.getKey()), e.getValue());
                }
            }
            next.put(section, merged);
        }
        Map<String, Object> branding = (Map<String, Object>) next.get("branding");
        for (Map.Entry<String, Object> e : branding.entrySet()) {
            String v = e.getValue() == null ? "" : e.getValue().toString().trim();
            if (v.length() > 300) throw ApiException.invalid("Branding '" + e.getKey() + "' is too long.", Map.of(e.getKey(), "too_long"));
            e.setValue(v);
        }
        if (!COLOR.matcher((String) branding.get("primaryColor")).matches()) {
            throw ApiException.invalid("Brand colour must look like #1f3a93.", Map.of("primaryColor", "invalid"));
        }
        Map<String, Object> numbering = (Map<String, Object>) next.get("numbering");
        String prefix = String.valueOf(numbering.get("prefix") == null ? "" : numbering.get("prefix")).trim();
        if (!prefix.matches("^[A-Za-z0-9/_.-]{0,20}$")) {
            throw ApiException.invalid("The number prefix may use letters, digits and - _ / . (up to 20).", Map.of("prefix", "invalid"));
        }
        numbering.put("prefix", prefix);
        int padding = numbering.get("padding") instanceof Number n ? n.intValue() : 5;
        numbering.put("padding", Math.max(1, Math.min(10, padding)));
        numbering.put("includeYear", Boolean.TRUE.equals(numbering.get("includeYear")));
        Map<String, Object> verification = (Map<String, Object>) next.get("verification");
        verification.replaceAll((k, v) -> Boolean.TRUE.equals(v));
        ((Map<String, Object>) next.get("approval")).replaceAll((k, v) -> Boolean.TRUE.equals(v));
        Map<String, Object> delivery = (Map<String, Object>) next.get("delivery");
        String subject = delivery.get("subject") == null ? "" : delivery.get("subject").toString().trim();
        String message = delivery.get("message") == null ? "" : delivery.get("message").toString().trim();
        if (subject.isEmpty() || subject.length() > 200) throw ApiException.invalid("The e-mail subject must be 1-200 characters.", Map.of("subject", "invalid"));
        if (message.isEmpty() || message.length() > 4000) throw ApiException.invalid("The e-mail message must be 1-4000 characters.", Map.of("message", "invalid"));
        delivery.put("subject", subject);
        delivery.put("message", message);
        delivery.put("attachPdf", !Boolean.FALSE.equals(delivery.get("attachPdf")));

        jdbc.update("UPDATE workspaces SET name = ?, settings = ? WHERE id = ?", name, Json.write(next), workspaceId);
        audit.log(workspaceId, actor, "settings.update", "workspace:" + workspaceId, null);
        return settings(workspaceId);
    }

    public void setLogo(Actor actor, long workspaceId, Long assetId) {
        jdbc.update("UPDATE workspaces SET logo_asset_id = ? WHERE id = ?", assetId, workspaceId);
        audit.log(workspaceId, actor, "settings.logo", "workspace:" + workspaceId, String.valueOf(assetId));
    }

    // ------------------------------------------------------------------ members

    public List<Map<String, Object>> members(long workspaceId) {
        return jdbc.queryForList("SELECT u.id AS user_id, u.name, u.email, m.role, m.created_at FROM memberships m "
                + "JOIN users u ON u.id = m.user_id WHERE m.workspace_id = ? ORDER BY u.name", workspaceId);
    }

    @Transactional
    public void changeRole(Actor actor, long workspaceId, long userId, Role role) {
        String cur = currentRole(workspaceId, userId);
        if ("OWNER".equals(cur) && role != Role.OWNER) requireAnotherOwner(workspaceId);
        jdbc.update("UPDATE memberships SET role = ? WHERE workspace_id = ? AND user_id = ?", role.name(), workspaceId, userId);
        audit.log(workspaceId, actor, "member.role", "user:" + userId, role.name());
    }

    @Transactional
    public void removeMember(Actor actor, long workspaceId, long userId) {
        String cur = currentRole(workspaceId, userId);
        if ("OWNER".equals(cur)) requireAnotherOwner(workspaceId);
        jdbc.update("DELETE FROM memberships WHERE workspace_id = ? AND user_id = ?", workspaceId, userId);
        audit.log(workspaceId, actor, "member.remove", "user:" + userId, null);
    }

    private String currentRole(long workspaceId, long userId) {
        List<String> r = jdbc.queryForList("SELECT role FROM memberships WHERE workspace_id = ? AND user_id = ?", String.class, workspaceId, userId);
        if (r.isEmpty()) throw ApiException.notFound("Member");
        return r.get(0);
    }

    private void requireAnotherOwner(long workspaceId) {
        Integer owners = jdbc.queryForObject("SELECT COUNT(*) FROM memberships WHERE workspace_id = ? AND role = 'OWNER'", Integer.class, workspaceId);
        if (owners == null || owners < 2) throw ApiException.conflict("A workspace needs at least one owner. Make someone else an owner first.");
    }

    // ------------------------------------------------------------------ invitations

    public Map<String, Object> invite(Actor actor, long workspaceId, String email, Role role) {
        String e = AuthService.normalizeEmail(email);
        Integer already = jdbc.queryForObject("SELECT COUNT(*) FROM memberships m JOIN users u ON u.id = m.user_id "
                + "WHERE m.workspace_id = ? AND u.email = ?", Integer.class, workspaceId, e);
        if (already != null && already > 0) throw ApiException.conflict(e + " is already a member of this workspace.");
        jdbc.update("UPDATE invitations SET revoked_at = ? WHERE workspace_id = ? AND email = ? AND accepted_at IS NULL AND revoked_at IS NULL",
                Times.now(), workspaceId, e);
        String token = Tokens.secret();
        jdbc.update("INSERT INTO invitations (workspace_id, email, role, token_hash, invited_by, created_at, expires_at) VALUES (?,?,?,?,?,?,?)",
                workspaceId, e, role.name(), Tokens.sha256(token), actor.userId(), Times.now(), Times.plusSeconds(INVITE_TTL_SECONDS));
        String wsName = jdbc.queryForObject("SELECT name FROM workspaces WHERE id = ?", String.class, workspaceId);
        String link = publicUrl + "/invite/" + token;
        mailer.send(e, "You're invited to " + wsName + " on Certificate Editor",
                actor.name() + " invited you to join \"" + wsName + "\" as " + role.name().toLowerCase() + ".\n\nAccept the invitation (valid for 7 days):\n" + link);
        audit.log(workspaceId, actor, "member.invite", e, role.name());
        return Map.of("email", e, "role", role.name(), "link", link, "emailSent", mailer.configured());
    }

    public List<Map<String, Object>> pendingInvitations(long workspaceId) {
        return jdbc.queryForList("SELECT id, email, role, created_at, expires_at FROM invitations WHERE workspace_id = ? "
                + "AND accepted_at IS NULL AND revoked_at IS NULL AND expires_at > ? ORDER BY created_at DESC", workspaceId, Times.now());
    }

    public void revokeInvitation(Actor actor, long workspaceId, long invitationId) {
        int n = jdbc.update("UPDATE invitations SET revoked_at = ? WHERE id = ? AND workspace_id = ? AND accepted_at IS NULL",
                Times.now(), invitationId, workspaceId);
        if (n == 0) throw ApiException.notFound("Invitation");
        audit.log(workspaceId, actor, "member.invite.revoke", "invitation:" + invitationId, null);
    }

    private Map<String, Object> validInvitation(String token) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT i.id, i.workspace_id, i.email, i.role, i.expires_at, i.accepted_at, "
                + "i.revoked_at, w.name AS workspace_name FROM invitations i JOIN workspaces w ON w.id = i.workspace_id WHERE i.token_hash = ?",
                Tokens.sha256(token == null ? "" : token));
        if (rows.isEmpty()) throw ApiException.notFound("Invitation");
        Map<String, Object> inv = rows.get(0);
        if (inv.get("accepted_at") != null) throw ApiException.conflict("This invitation has already been used. Sign in to continue.");
        if (inv.get("revoked_at") != null || ((Timestamp) inv.get("expires_at")).before(Times.now())) {
            throw new ApiException(410, "invitation_expired", "This invitation has expired or was withdrawn. Ask the workspace owner for a new one.");
        }
        return inv;
    }

    public Map<String, Object> describeInvitation(String token) {
        Map<String, Object> inv = validInvitation(token);
        Integer hasAccount = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE email = ?", Integer.class, inv.get("email"));
        return Map.of("workspaceName", inv.get("workspace_name"), "email", inv.get("email"), "role", inv.get("role"),
                "hasAccount", hasAccount != null && hasAccount > 0);
    }

    public void checkInvitationFor(String token, String email) {
        Map<String, Object> inv = validInvitation(token);
        if (!inv.get("email").equals(AuthService.normalizeEmail(email))) {
            throw ApiException.forbidden("This invitation was sent to " + inv.get("email") + ". Sign up with that address.");
        }
    }

    @Transactional
    public Map<String, Object> acceptInvitation(String token, Actor actor) {
        if (actor.isApiKey()) throw ApiException.forbidden("API keys cannot accept invitations.");
        Map<String, Object> inv = validInvitation(token);
        if (!inv.get("email").equals(actor.email())) {
            throw ApiException.forbidden("This invitation was sent to " + inv.get("email") + ", but you are signed in as " + actor.email() + ".");
        }
        long ws = ((Number) inv.get("workspace_id")).longValue();
        Integer member = jdbc.queryForObject("SELECT COUNT(*) FROM memberships WHERE workspace_id = ? AND user_id = ?", Integer.class, ws, actor.userId());
        if (member == null || member == 0) {
            jdbc.update("INSERT INTO memberships (workspace_id, user_id, role, created_at) VALUES (?,?,?,?)", ws, actor.userId(), inv.get("role"), Times.now());
        }
        jdbc.update("UPDATE invitations SET accepted_at = ? WHERE id = ?", Times.now(), inv.get("id"));
        audit.log(ws, actor, "member.join", "user:" + actor.userId(), (String) inv.get("role"));
        return Map.of("workspaceId", ws, "workspaceName", inv.get("workspace_name"), "role", inv.get("role"));
    }

    // ------------------------------------------------------------------ API keys

    public List<Map<String, Object>> apiKeys(long workspaceId) {
        return jdbc.queryForList("SELECT id, name, key_prefix, role, created_at, last_used_at FROM api_keys "
                + "WHERE workspace_id = ? AND revoked_at IS NULL ORDER BY created_at DESC", workspaceId);
    }

    public Map<String, Object> createApiKey(Actor actor, long workspaceId, String name, Role role) {
        if (role == Role.OWNER) throw ApiException.badRequest("API keys can be EDITOR, ISSUER or VIEWER.");
        String n = name == null || name.isBlank() ? "API key" : name.trim();
        if (n.length() > 80) throw ApiException.invalid("The key name is too long.", Map.of("name", "too_long"));
        String key = "ce_" + Tokens.secret();
        jdbc.update("INSERT INTO api_keys (workspace_id, name, key_prefix, key_hash, role, created_by, created_at) VALUES (?,?,?,?,?,?,?)",
                workspaceId, n, key.substring(0, 10), Tokens.sha256(key), role.name(), actor.userId(), Times.now());
        audit.log(workspaceId, actor, "apikey.create", n, role.name());
        return Map.of("name", n, "role", role.name(), "key", key,
                "message", "Copy this key now. It will not be shown again.");
    }

    public void revokeApiKey(Actor actor, long workspaceId, long id) {
        int n = jdbc.update("UPDATE api_keys SET revoked_at = ? WHERE id = ? AND workspace_id = ? AND revoked_at IS NULL", Times.now(), id, workspaceId);
        if (n == 0) throw ApiException.notFound("API key");
        audit.log(workspaceId, actor, "apikey.revoke", "apikey:" + id, null);
    }

    public List<Map<String, Object>> auditLog(long workspaceId) {
        return auditLog(workspaceId, 200);
    }

    public List<Map<String, Object>> auditLog(long workspaceId, int limit) {
        return jdbc.queryForList("SELECT actor, action, target, detail, created_at FROM audit_log WHERE workspace_id = ? "
                + "ORDER BY id DESC LIMIT " + Math.max(1, Math.min(limit, 50000)), workspaceId);
    }

    /** E-mail addresses of members who hold a permission (used for approval notices). */
    public List<String> emailsWith(long workspaceId, Perm perm) {
        return jdbc.queryForList("SELECT u.email, m.role FROM memberships m JOIN users u ON u.id = m.user_id WHERE m.workspace_id = ?", workspaceId)
                .stream().filter(r -> Role.parse((String) r.get("role")).can(perm)).map(r -> (String) r.get("email")).toList();
    }

    public String userEmail(Long userId) {
        if (userId == null) return null;
        return jdbc.queryForList("SELECT email FROM users WHERE id = ?", String.class, userId).stream().findFirst().orElse(null);
    }
}
