package app.certeditor.doc;

import app.certeditor.auth.Actor;
import app.certeditor.common.ApiException;
import app.certeditor.common.Audit;
import app.certeditor.common.Rows;
import app.certeditor.common.Times;
import app.certeditor.common.Tokens;
import app.certeditor.storage.FileStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;

import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Revocable links to one certificate PDF or one library document. This is document access, kept
 * apart from public verification: a QR code only proves a certificate's status, while a share
 * link (or workspace membership) is needed to download the file.
 *
 * <p>Only a SHA-256 of the token is stored. A link is valid while it is not revoked, not past its
 * expiry, and its target is still available (an archived document or revoked certificate denies
 * downloads; the verification page keeps showing the certificate's own status).
 */
@Service
public class ShareService {
    public enum Target { CERTIFICATE, DOCUMENT }

    public record Created(long id, String token, String url, Map<String, Object> link) { }

    /** A resolved, usable link. */
    public record Resolved(long linkId, long workspaceId, Target type, long targetId) { }

    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    static final Pattern TOKEN = Pattern.compile("^[A-Za-z0-9_-]{20,80}$");

    private final JdbcTemplate jdbc;
    private final Audit audit;
    private final FileStore store;
    private final String publicUrl;

    public ShareService(JdbcTemplate jdbc, Audit audit, FileStore store, @Value("${app.public-url}") String publicUrl) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.store = store;
        this.publicUrl = publicUrl.replaceAll("/+$", "");
    }

    public String url(String token) { return publicUrl + "/s/" + token; }

    // ------------------------------------------------------------------ create / list / revoke

    /**
     * Creates a link. {@code expiresInDays} 0 or null means no expiry. {@code via} is LINK (copied
     * by staff) or EMAIL (created for a delivery).
     */
    public Created create(Actor actor, long ws, Target type, long targetId, String label, String recipientEmail, Integer expiresInDays, String via) {
        Map<String, Object> target = target(ws, type, targetId);
        if (type == Target.CERTIFICATE && "REVOKED".equals(target.get("status"))) {
            throw ApiException.conflict("Certificate " + target.get("certificate_no") + " is revoked, so it cannot be shared.");
        }
        if (type == Target.DOCUMENT && "ARCHIVED".equals(target.get("status"))) throw ApiException.conflict("Archived documents cannot be shared.");
        String email = recipientEmail == null || recipientEmail.isBlank() ? null : recipientEmail.trim();
        if (email != null && (email.length() > 254 || !EMAIL.matcher(email).matches())) {
            throw ApiException.invalid("'" + email + "' is not a valid e-mail address.", Map.of("email", "invalid"));
        }
        if (expiresInDays != null && (expiresInDays < 0 || expiresInDays > 3650)) {
            throw ApiException.invalid("Expiry must be between 1 and 3650 days, or none.", Map.of("expiresInDays", "range"));
        }
        String lbl = label == null || label.isBlank() ? null : label.trim();
        if (lbl != null && lbl.length() > 200) throw ApiException.invalid("The label is too long (200 max).", Map.of("label", "too_long"));
        Timestamp expires = expiresInDays == null || expiresInDays == 0 ? null : Times.plusSeconds(expiresInDays * 86400L);
        String token = Tokens.secret();
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(c -> {
            PreparedStatement ps = c.prepareStatement("INSERT INTO share_links (workspace_id, token_hash, target_type, target_id, label, recipient_email, "
                    + "expires_at, created_by, created_via, created_at) VALUES (?,?,?,?,?,?,?,?,?,?)", new String[]{"id"});
            ps.setLong(1, ws);
            ps.setString(2, Tokens.sha256(token));
            ps.setString(3, type.name());
            ps.setLong(4, targetId);
            ps.setString(5, lbl);
            ps.setString(6, email);
            ps.setTimestamp(7, expires);
            if (actor == null || actor.userId() == null) ps.setNull(8, java.sql.Types.BIGINT); else ps.setLong(8, actor.userId());
            ps.setString(9, via);
            ps.setTimestamp(10, Times.now());
            return ps;
        }, keys);
        long id = keys.getKey().longValue();
        audit.log(ws, actor, "share.create", type.name().toLowerCase() + ":" + targetId,
                "link " + id + (email == null ? "" : " for " + email) + (expires == null ? ", no expiry" : ", expires " + Times.iso(expires).substring(0, 10)));
        return new Created(id, token, url(token), link(ws, id));
    }

    public List<Map<String, Object>> list(long ws, Target type, long targetId) {
        target(ws, type, targetId);
        List<Map<String, Object>> out = Rows.out(jdbc.queryForList("SELECT s.id, s.label, s.recipient_email, s.expires_at, s.revoked_at, s.created_via, "
                + "s.created_at, s.access_count, s.last_accessed_at, u.name AS created_by_name FROM share_links s LEFT JOIN users u ON u.id = s.created_by "
                + "WHERE s.workspace_id = ? AND s.target_type = ? AND s.target_id = ? ORDER BY s.id DESC", ws, type.name(), targetId));
        out.forEach(this::withState);
        return out;
    }

    private Map<String, Object> link(long ws, long id) {
        List<Map<String, Object>> rows = Rows.out(jdbc.queryForList("SELECT id, target_type, target_id, label, recipient_email, expires_at, revoked_at, "
                + "created_via, created_at, access_count, last_accessed_at FROM share_links WHERE id = ? AND workspace_id = ?", id, ws));
        if (rows.isEmpty()) throw ApiException.notFound("Share link");
        return withState(rows.get(0));
    }

    private Map<String, Object> withState(Map<String, Object> l) {
        String state = l.get("revokedAt") != null ? "REVOKED"
                : l.get("expiresAt") instanceof String e && e.compareTo(Times.iso(Times.now())) < 0 ? "EXPIRED" : "ACTIVE";
        l.put("state", state);
        return l;
    }

    public Map<String, Object> revoke(Actor actor, long ws, long id) {
        Map<String, Object> l = link(ws, id);
        if (l.get("revokedAt") == null) {
            jdbc.update("UPDATE share_links SET revoked_at = ?, revoked_by = ? WHERE id = ? AND workspace_id = ? AND revoked_at IS NULL",
                    Times.now(), actor.userId(), id, ws);
            audit.log(ws, actor, "share.revoke", String.valueOf(l.get("targetType")).toLowerCase() + ":" + l.get("targetId"), "link " + id);
        }
        return link(ws, id);
    }

    /** Revokes every active link to a target (used when a certificate is revoked). */
    public int revokeAll(Actor actor, long ws, Target type, long targetId) {
        return jdbc.update("UPDATE share_links SET revoked_at = ?, revoked_by = ? WHERE workspace_id = ? AND target_type = ? AND target_id = ? "
                + "AND revoked_at IS NULL", Times.now(), actor == null ? null : actor.userId(), ws, type.name(), targetId);
    }

    // ------------------------------------------------------------------ public access

    /** Finds the link for a token, or throws 404 (unknown) / 410 (revoked, expired, or target unavailable). */
    public Resolved resolve(String token) {
        if (token == null || !TOKEN.matcher(token).matches()) throw ApiException.notFound("Link");
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM share_links WHERE token_hash = ?", Tokens.sha256(token));
        if (rows.isEmpty()) throw ApiException.notFound("Link");
        Map<String, Object> l = rows.get(0);
        if (l.get("revoked_at") != null) throw gone("revoked", "This link has been withdrawn by the sender. Ask them for a new one.");
        if (l.get("expires_at") instanceof Timestamp t && t.before(Times.now())) {
            throw gone("expired", "This link expired on " + Times.iso(t).substring(0, 10) + ". Ask the sender for a new one.");
        }
        return new Resolved(((Number) l.get("id")).longValue(), ((Number) l.get("workspace_id")).longValue(),
                Target.valueOf((String) l.get("target_type")), ((Number) l.get("target_id")).longValue());
    }

    static ApiException gone(String code, String message) { return new ApiException(410, code, message); }

    /** The file behind a resolved link; refuses revoked certificates and archived documents. Counts the access. */
    public Download download(Resolved r) {
        Map<String, Object> t = target(r.workspaceId(), r.type(), r.targetId());
        if (r.type() == Target.CERTIFICATE && "REVOKED".equals(t.get("status"))) {
            throw gone("certificate_revoked", "The issuer has revoked this certificate, so it can no longer be downloaded.");
        }
        if (r.type() == Target.DOCUMENT && "ARCHIVED".equals(t.get("status"))) throw gone("unavailable", "This document is no longer available.");
        jdbc.update("UPDATE share_links SET access_count = access_count + 1, last_accessed_at = ? WHERE id = ?", Times.now(), r.linkId());
        audit.log(r.workspaceId(), null, "share.download", r.type().name().toLowerCase() + ":" + r.targetId(), "link " + r.linkId());
        String name = r.type() == Target.CERTIFICATE ? (String) t.get("certificate_no") : (String) t.get("title");
        String key = r.type() == Target.CERTIFICATE ? (String) t.get("pdf_key") : (String) t.get("storage_key");
        return new Download(name.replaceAll("[^A-Za-z0-9._ -]", "_") + ".pdf", store.get(key));
    }

    public record Download(String filename, byte[] bytes) { }

    /** What the recipient page shows: title, issuer and status. Never the e-mail or internal notes. */
    public Map<String, Object> describe(Resolved r) {
        Map<String, Object> t = target(r.workspaceId(), r.type(), r.targetId());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", r.type().name());
        if (r.type() == Target.CERTIFICATE) {
            out.put("title", t.get("template_name") + " " + t.get("certificate_no"));
            out.put("certificateNo", t.get("certificate_no"));
            out.put("recipientName", t.get("recipient_name"));
            out.put("issuedOn", Times.iso((Timestamp) t.get("issued_at")).substring(0, 10));
            String status = (String) t.get("status");
            if ("ISSUED".equals(status) && t.get("expires_on") != null && t.get("expires_on").toString().compareTo(java.time.LocalDate.now().toString()) < 0) status = "EXPIRED";
            out.put("certificateStatus", status);
            out.put("available", !"REVOKED".equals(t.get("status")));
        } else {
            out.put("title", t.get("title"));
            out.put("description", t.get("description"));
            out.put("pageCount", t.get("page_count"));
            out.put("available", !"ARCHIVED".equals(t.get("status")));
        }
        Map<String, Object> l = jdbc.queryForMap("SELECT expires_at FROM share_links WHERE id = ?", r.linkId());
        if (l.get("expires_at") != null) out.put("expiresAt", Times.iso((Timestamp) l.get("expires_at")));
        return out;
    }

    Map<String, Object> target(long ws, Target type, long id) {
        List<Map<String, Object>> rows = type == Target.CERTIFICATE
                ? jdbc.queryForList("SELECT c.*, t.name AS template_name FROM certificates c JOIN templates t ON t.id = c.template_id "
                        + "WHERE c.id = ? AND c.workspace_id = ?", id, ws)
                : jdbc.queryForList("SELECT * FROM documents WHERE id = ? AND workspace_id = ?", id, ws);
        if (rows.isEmpty()) throw ApiException.notFound(type == Target.CERTIFICATE ? "Certificate" : "Document");
        return rows.get(0);
    }
}
