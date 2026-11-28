package app.certeditor.issue;

import app.certeditor.auth.Actor;
import app.certeditor.auth.Mailer;
import app.certeditor.common.ApiException;
import app.certeditor.common.Audit;
import app.certeditor.common.Rows;
import app.certeditor.common.Times;
import app.certeditor.common.Tokens;
import app.certeditor.doc.ShareService;
import app.certeditor.storage.FileStore;
import app.certeditor.template.RenderService;
import app.certeditor.workspace.WorkspaceService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * E-mails certificates and library documents. Requests are queued as rows in {@code deliveries}
 * and sent by a background loop, so a slow or failing mail server never blocks issuing, a restart
 * loses nothing, and every attempt is recorded for the sender.
 *
 * <p>Each e-mail carries its own revocable share link (and, for certificates, optionally the PDF).
 * Statuses: QUEUED → SENDING → SENT (accepted by the mail server) | FAILED, LOGGED when SMTP is not
 * configured, SKIPPED when the same certificate was already sent to the same address in the batch.
 * A mail provider can later confirm delivery or report a bounce through the webhook; that is kept
 * apart in {@code provider_status}.
 *
 * <p>Retries are idempotent: a delivery recorded as SENT/LOGGED is never sent again, and a
 * retry only re-queues FAILED deliveries that have no later successful one.
 */
@Service
public class DeliveryService {
    private static final Logger log = LoggerFactory.getLogger(DeliveryService.class);
    static final int MAX_ATTEMPTS = 3;
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final List<String> PROVIDER_EVENTS = List.of("DELIVERED", "BOUNCED", "DROPPED", "DEFERRED", "COMPLAINED", "OPENED");

    private final JdbcTemplate jdbc;
    private final Mailer mailer;
    private final FileStore store;
    private final WorkspaceService workspaces;
    private final RenderService render;
    private final Audit audit;
    private final ShareService shares;

    public DeliveryService(JdbcTemplate jdbc, Mailer mailer, FileStore store, WorkspaceService workspaces, RenderService render, Audit audit,
                           ShareService shares) {
        this.jdbc = jdbc;
        this.mailer = mailer;
        this.store = store;
        this.workspaces = workspaces;
        this.render = render;
        this.audit = audit;
        this.shares = shares;
    }

    // ------------------------------------------------------------------ queueing

    /** Queues one certificate for e-mail, to its recipient's address or to {@code override}. */
    public Map<String, Object> sendCertificate(Actor actor, long ws, long certId, String override) {
        Map<String, Object> c = cert(ws, certId);
        if ("REVOKED".equals(c.get("status"))) throw ApiException.conflict("Certificate " + c.get("certificate_no") + " is revoked and cannot be sent.");
        String to = override != null && !override.isBlank() ? override.trim() : (String) c.get("recipient_email");
        if (to == null || to.isBlank()) throw ApiException.invalid("This certificate has no recipient e-mail. Enter an address to send it to.", Map.of("email", "required"));
        requireEmail(to);
        long id = insertCertificate(actor, ws, certId, null, to, (String) c.get("recipient_name"));
        audit.log(ws, actor, "certificate.send", "certificate:" + certId, c.get("certificate_no") + " to " + to);
        return delivery(ws, id);
    }

    /**
     * Queues every issued certificate of a batch that has a recipient e-mail and no delivery that
     * succeeded or is on its way. Safe to repeat: already-sent certificates are never sent again.
     */
    public Map<String, Object> sendJob(Actor actor, long ws, long jobId) {
        List<Map<String, Object>> certs = jdbc.queryForList("SELECT c.id, c.recipient_email, c.recipient_name FROM certificates c WHERE c.workspace_id = ? "
                + "AND c.job_id = ? AND c.status = 'ISSUED' AND c.recipient_email IS NOT NULL AND NOT EXISTS (SELECT 1 FROM deliveries d "
                + "WHERE d.certificate_id = c.id AND d.status IN ('QUEUED','SENDING','SENT','LOGGED'))", ws, jobId);
        int n = 0;
        for (Map<String, Object> c : certs) {
            String to = (String) c.get("recipient_email");
            if (!EMAIL.matcher(to).matches()) continue;
            // A failed delivery for this certificate is retried in place (same link); otherwise a new one.
            List<Long> failed = jdbc.queryForList("SELECT id FROM deliveries WHERE certificate_id = ? AND job_id = ? AND status = 'FAILED' "
                    + "ORDER BY id DESC", Long.class, c.get("id"), jobId);
            if (!failed.isEmpty()) requeue(failed.get(0));
            else insertCertificate(actor, ws, ((Number) c.get("id")).longValue(), jobId, to, (String) c.get("recipient_name"));
            n++;
        }
        if (n == 0) throw ApiException.conflict("Every certificate in this batch with an e-mail address has already been sent or queued.");
        audit.log(ws, actor, "job.send", "job:" + jobId, n + " e-mails queued");
        return jobSummary(ws, jobId);
    }

    /** Used by the batch worker: queue a just-issued certificate once (a resumed job does not queue twice). */
    void queueFromJob(long ws, long certId, long jobId, String email, Long requestedBy) {
        if (email == null || !EMAIL.matcher(email).matches()) return;
        Integer existing = jdbc.queryForObject("SELECT COUNT(*) FROM deliveries WHERE certificate_id = ? AND job_id = ?", Integer.class, certId, jobId);
        if (existing != null && existing > 0) return;
        String name = jdbc.queryForObject("SELECT recipient_name FROM certificates WHERE id = ?", String.class, certId);
        insertCertificate(requestedBy == null ? null : Actor.user(requestedBy, "job", "job"), ws, certId, jobId, email, name);
    }

    /** Shares a library document with one person by e-mail (with a revocable, optionally expiring link). */
    public Map<String, Object> sendDocument(Actor actor, long ws, long documentId, String email, String name, String note, Integer expiresInDays) {
        requireEmail(email == null ? "" : email.trim());
        String n = name == null || name.isBlank() ? null : name.trim();
        String msg = note == null || note.isBlank() ? null : note.trim();
        if (n != null && n.length() > 200) throw ApiException.invalid("The name is too long.", Map.of("name", "too_long"));
        if (msg != null && msg.length() > 1000) throw ApiException.invalid("The message is too long (1000 max).", Map.of("note", "too_long"));
        ShareService.Created link = shares.create(actor, ws, ShareService.Target.DOCUMENT, documentId, "E-mail to " + email.trim(), email.trim(), expiresInDays, "EMAIL");
        long id = insert(ws, null, documentId, null, email.trim(), n, msg, actor == null ? null : actor.userId(), link);
        audit.log(ws, actor, "document.send", "document:" + documentId, "to " + email.trim());
        return delivery(ws, id);
    }

    @SuppressWarnings("unchecked")
    private long insertCertificate(Actor actor, long ws, long certId, Long jobId, String to, String name) {
        Map<String, Object> d = (Map<String, Object>) workspaces.settings(ws).get("delivery");
        ShareService.Created link = null;
        if (!Boolean.FALSE.equals(d.get("includeLink"))) {
            int days = d.get("linkDays") instanceof Number n ? n.intValue() : 30;
            link = shares.create(actor, ws, ShareService.Target.CERTIFICATE, certId, "E-mail to " + to, to, days, "EMAIL");
        }
        return insert(ws, certId, null, jobId, to, name, null, actor == null ? null : actor.userId(), link);
    }

    private long insert(long ws, Long certId, Long docId, Long jobId, String to, String name, String note, Long by, ShareService.Created link) {
        org.springframework.jdbc.support.GeneratedKeyHolder keys = new org.springframework.jdbc.support.GeneratedKeyHolder();
        jdbc.update(con -> {
            java.sql.PreparedStatement ps = con.prepareStatement("INSERT INTO deliveries (workspace_id, certificate_id, document_id, job_id, email, "
                    + "recipient_name, note, status, requested_by, created_at, next_attempt_at, share_link_id, link_token, provider_ref) "
                    + "VALUES (?,?,?,?,?,?,?,'QUEUED',?,?,?,?,?,?)", new String[]{"id"});
            ps.setLong(1, ws);
            setLong(ps, 2, certId);
            setLong(ps, 3, docId);
            setLong(ps, 4, jobId);
            ps.setString(5, to);
            ps.setString(6, name);
            ps.setString(7, note);
            setLong(ps, 8, by);
            ps.setTimestamp(9, Times.now());
            ps.setTimestamp(10, Times.now());
            setLong(ps, 11, link == null ? null : link.id());
            ps.setString(12, link == null ? null : link.token());
            ps.setString(13, Tokens.code(24));
            return ps;
        }, keys);
        return keys.getKey().longValue();
    }

    /**
     * Retries one failed delivery with its original link. Refused (409) when it already
     * succeeded, is on its way, or the same item was sent to the same address since.
     */
    public Map<String, Object> retry(Actor actor, long ws, long deliveryId) {
        Map<String, Object> d = jdbc.queryForList("SELECT * FROM deliveries WHERE id = ? AND workspace_id = ?", deliveryId, ws).stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("Delivery"));
        if (!"FAILED".equals(d.get("status"))) throw ApiException.conflict("Only failed deliveries can be retried; this one is " + d.get("status") + ".");
        String col = d.get("certificate_id") != null ? "certificate_id" : "document_id";
        Integer later = jdbc.queryForObject("SELECT COUNT(*) FROM deliveries WHERE " + col + " = ? AND LOWER(email) = LOWER(?) AND id <> ? "
                + "AND status IN ('QUEUED','SENDING','SENT','LOGGED')", Integer.class, d.get(col), d.get("email"), deliveryId);
        if (later != null && later > 0) throw ApiException.conflict("This was already sent to " + d.get("email") + " (or is being sent); it will not be sent twice.");
        requeue(deliveryId);
        audit.log(ws, actor, "delivery.retry", "delivery:" + deliveryId, (String) d.get("email"));
        return delivery(ws, deliveryId);
    }

    private void requeue(long id) {
        jdbc.update("UPDATE deliveries SET status = 'QUEUED', attempts = 0, error = NULL, next_attempt_at = ? WHERE id = ? AND status = 'FAILED'", Times.now(), id);
    }

    private static void requireEmail(String to) {
        if (to.isEmpty() || to.length() > 254 || !EMAIL.matcher(to).matches()) {
            throw ApiException.invalid("'" + to + "' is not a valid e-mail address.", Map.of("email", "invalid"));
        }
    }

    // ------------------------------------------------------------------ reading

    private static final String COLUMNS = "d.id, d.certificate_id, d.document_id, d.job_id, d.email, d.recipient_name, d.status, d.attempts, d.error, "
            + "d.created_at, d.sent_at, d.share_link_id, d.provider_status, d.provider_detail, d.provider_event_at, s.revoked_at AS link_revoked_at, "
            + "s.expires_at AS link_expires_at, s.access_count AS link_opened";

    public List<Map<String, Object>> forCertificate(long ws, long certId) {
        cert(ws, certId);
        return Rows.out(jdbc.queryForList("SELECT " + COLUMNS + " FROM deliveries d LEFT JOIN share_links s ON s.id = d.share_link_id "
                + "WHERE d.workspace_id = ? AND d.certificate_id = ? ORDER BY d.id DESC", ws, certId));
    }

    public List<Map<String, Object>> forDocument(long ws, long docId) {
        return Rows.out(jdbc.queryForList("SELECT " + COLUMNS + " FROM deliveries d LEFT JOIN share_links s ON s.id = d.share_link_id "
                + "WHERE d.workspace_id = ? AND d.document_id = ? ORDER BY d.id DESC", ws, docId));
    }

    /** Counts per status for a batch (latest delivery per certificate), plus provider confirmations. */
    public Map<String, Object> jobSummary(long ws, long jobId) {
        Map<String, Object> out = new LinkedHashMap<>(Map.of("queued", 0, "sent", 0, "logged", 0, "failed", 0, "skipped", 0, "delivered", 0, "bounced", 0));
        String latest = "d.id = (SELECT MAX(d2.id) FROM deliveries d2 WHERE d2.certificate_id = d.certificate_id AND d2.status <> 'SKIPPED')";
        jdbc.queryForList("SELECT d.status, COUNT(*) AS n FROM deliveries d WHERE d.workspace_id = ? AND d.job_id = ? AND " + latest + " GROUP BY d.status",
                ws, jobId).forEach(r -> {
                    String s = ((String) r.get("status")).toLowerCase();
                    out.merge("sending".equals(s) ? "queued" : s, ((Number) r.get("n")).intValue(), (a, b) -> ((Number) a).intValue() + ((Number) b).intValue());
                });
        jdbc.queryForList("SELECT d.provider_status, COUNT(*) AS n FROM deliveries d WHERE d.workspace_id = ? AND d.job_id = ? AND d.provider_status "
                + "IN ('DELIVERED','BOUNCED','DROPPED') AND " + latest + " GROUP BY d.provider_status", ws, jobId).forEach(r ->
                out.merge("DELIVERED".equals(r.get("provider_status")) ? "delivered" : "bounced", ((Number) r.get("n")).intValue(),
                        (a, b) -> ((Number) a).intValue() + ((Number) b).intValue()));
        out.put("noEmail", jdbc.queryForObject("SELECT COUNT(*) FROM certificates WHERE workspace_id = ? AND job_id = ? AND recipient_email IS NULL",
                Integer.class, ws, jobId));
        out.put("failures", Rows.out(jdbc.queryForList("SELECT d.id, c.certificate_no, d.email, d.error, d.provider_status FROM deliveries d "
                + "JOIN certificates c ON c.id = d.certificate_id WHERE d.workspace_id = ? AND d.job_id = ? AND (d.status = 'FAILED' OR d.provider_status "
                + "IN ('BOUNCED','DROPPED')) AND " + latest + " ORDER BY c.serial_no LIMIT 100", ws, jobId)));
        return out;
    }

    private Map<String, Object> delivery(long ws, long id) {
        return Rows.out(jdbc.queryForMap("SELECT " + COLUMNS + " FROM deliveries d LEFT JOIN share_links s ON s.id = d.share_link_id "
                + "WHERE d.id = ? AND d.workspace_id = ?", id, ws));
    }

    private Map<String, Object> cert(long ws, long certId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT c.id, c.certificate_no, c.status, c.recipient_email, c.recipient_name FROM certificates c "
                + "WHERE c.id = ? AND c.workspace_id = ?", certId, ws);
        if (rows.isEmpty()) throw ApiException.notFound("Certificate");
        return rows.get(0);
    }

    // ------------------------------------------------------------------ provider events

    /**
     * Records what the mail provider reported for a delivery (matched by the X-CE-Delivery header
     * value it echoes back). Returns false when the reference is unknown.
     */
    public boolean providerEvent(String ref, String event, String detail) {
        String ev = event == null ? "" : event.trim().toUpperCase();
        if (ref == null || !ref.matches("^[A-Z0-9]{8,64}$") || !PROVIDER_EVENTS.contains(ev)) return false;
        String det = detail == null ? null : detail.substring(0, Math.min(500, detail.length()));
        // "Opened" never downgrades a delivered/bounced outcome.
        int n = "OPENED".equals(ev)
                ? jdbc.update("UPDATE deliveries SET provider_status = COALESCE(provider_status, 'OPENED'), provider_event_at = ? WHERE provider_ref = ?", Times.now(), ref)
                : jdbc.update("UPDATE deliveries SET provider_status = ?, provider_detail = ?, provider_event_at = ? WHERE provider_ref = ?", ev, det, Times.now(), ref);
        return n > 0;
    }

    // ------------------------------------------------------------------ sending

    @Scheduled(fixedDelay = 2000, initialDelay = 3000)
    public void process() {
        List<Long> due = jdbc.queryForList("SELECT id FROM deliveries WHERE status IN ('QUEUED','SENDING') AND next_attempt_at <= ? ORDER BY id LIMIT 25",
                Long.class, Times.now());
        for (Long id : due) {
            // Claim it: one instance wins. SENDING with an old next_attempt_at is a send that died mid-way.
            int n = jdbc.update("UPDATE deliveries SET status = 'SENDING', attempts = attempts + 1, next_attempt_at = ? "
                    + "WHERE id = ? AND status IN ('QUEUED','SENDING') AND next_attempt_at <= ?", Times.plusSeconds(300), id, Times.now());
            if (n != 1) continue;
            try { send(id); } catch (Exception e) {
                log.warn("Delivery {} failed unexpectedly", id, e);
                failed(id, "Unexpected error: " + e.getClass().getSimpleName());
            }
        }
    }

    @SuppressWarnings("unchecked")
    private void send(long id) {
        Map<String, Object> d = jdbc.queryForMap("SELECT * FROM deliveries WHERE id = ?", id);
        if (((Number) d.get("attempts")).intValue() > MAX_ATTEMPTS) { finalFail(id, "Gave up after " + MAX_ATTEMPTS + " attempts."); return; }
        long ws = ((Number) d.get("workspace_id")).longValue();
        String to = (String) d.get("email");

        // Never send the same certificate to the same address twice within a batch.
        if (d.get("job_id") != null && d.get("certificate_id") != null) {
            Integer dup = jdbc.queryForObject("SELECT COUNT(*) FROM deliveries WHERE certificate_id = ? AND LOWER(email) = LOWER(?) AND id <> ? "
                    + "AND status IN ('SENT','LOGGED')", Integer.class, d.get("certificate_id"), to, id);
            if (dup != null && dup > 0) {
                jdbc.update("UPDATE deliveries SET status = 'SKIPPED', error = 'Already sent to this address', link_token = NULL WHERE id = ?", id);
                return;
            }
        }
        Map<String, Object> settings = workspaces.settings(ws);
        Map<String, Object> branding = (Map<String, Object>) settings.get("branding");
        Map<String, Object> delivery = (Map<String, Object>) settings.get("delivery");
        String org = String.valueOf(branding.getOrDefault("orgName", settings.get("name")));
        String token = (String) d.get("link_token");
        String downloadUrl = token == null ? "" : shares.url(token);
        String replyTo = branding.get("email") instanceof String s && EMAIL.matcher(s).matches() ? s : null;
        String expiresNote = "";
        if (d.get("share_link_id") != null) {
            Map<String, Object> l = jdbc.queryForMap("SELECT revoked_at, expires_at FROM share_links WHERE id = ?", d.get("share_link_id"));
            if (l.get("revoked_at") != null) { finalFail(id, "The share link was revoked before the e-mail was sent."); return; }
            if (l.get("expires_at") instanceof Timestamp t) expiresNote = "The link works until " + Times.iso(t).substring(0, 10) + ".";
        }

        String subject, body, filename = null;
        byte[] pdf = null;
        if (d.get("certificate_id") != null) {
            Map<String, Object> c = jdbc.queryForMap("SELECT c.certificate_no, c.status, c.recipient_name, c.verify_code, c.pdf_key, t.name AS template_name "
                    + "FROM certificates c JOIN templates t ON t.id = c.template_id WHERE c.id = ?", d.get("certificate_id"));
            if ("REVOKED".equals(c.get("status"))) { finalFail(id, "The certificate was revoked before it was sent."); return; }
            boolean verifyOn = Boolean.TRUE.equals(((Map<String, Object>) settings.get("verification")).get("enabled"));
            Map<String, String> vars = new LinkedHashMap<>();
            vars.put("name", c.get("recipient_name") == null ? "Recipient" : (String) c.get("recipient_name"));
            vars.put("certificateNo", (String) c.get("certificate_no"));
            vars.put("certificateType", (String) c.get("template_name"));
            vars.put("org", org);
            vars.put("verifyUrl", verifyOn ? render.verifyUrl((String) c.get("verify_code")) : "");
            vars.put("downloadUrl", downloadUrl);
            subject = fill((String) delivery.get("subject"), vars).replaceAll("[\\r\\n]+", " ");
            body = fill((String) delivery.get("message"), vars);
            if (!expiresNote.isEmpty() && !downloadUrl.isEmpty()) body = body + "\n\n" + expiresNote;
            if (Boolean.TRUE.equals(delivery.get("attachPdf"))) {
                pdf = store.get((String) c.get("pdf_key"));
                filename = String.valueOf(c.get("certificate_no")).replaceAll("[^A-Za-z0-9._-]", "_") + ".pdf";
            }
        } else {
            Map<String, Object> doc = jdbc.queryForMap("SELECT title, status FROM documents WHERE id = ?", d.get("document_id"));
            if ("ARCHIVED".equals(doc.get("status"))) { finalFail(id, "The document was archived before it was sent."); return; }
            String sender = d.get("requested_by") == null ? org
                    : jdbc.queryForList("SELECT name FROM users WHERE id = ?", String.class, d.get("requested_by")).stream().findFirst().orElse(org);
            subject = (sender + " shared \"" + doc.get("title") + "\" with you").replaceAll("[\\r\\n]+", " ");
            StringBuilder b = new StringBuilder();
            b.append(d.get("recipient_name") == null ? "Hello," : "Hello " + d.get("recipient_name") + ",").append("\n\n");
            b.append(sender).append(" from ").append(org).append(" shared \"").append(doc.get("title")).append("\" with you.\n");
            if (d.get("note") != null) b.append("\n").append(d.get("note")).append("\n");
            b.append("\nOpen it here: ").append(downloadUrl).append("\n");
            if (!expiresNote.isEmpty()) b.append(expiresNote).append("\n");
            b.append("\nRegards,\n").append(org);
            body = b.toString();
        }

        Mailer.Result r = mailer.deliver(to, subject, body, org, replyTo, filename, pdf, Map.of("X-CE-Delivery", (String) d.get("provider_ref")));
        if ("FAILED".equals(r.status())) { failed(id, r.error()); return; }
        // The token is only needed to compose the message; drop it once it has gone out.
        jdbc.update("UPDATE deliveries SET status = ?, error = NULL, sent_at = ?, link_token = NULL WHERE id = ?", r.status(), Times.now(), id);
    }

    /** Replaces {{placeholders}}; lines whose placeholder is empty (no verification, no link) are dropped. */
    static String fill(String template, Map<String, String> vars) {
        String t = template == null ? "" : template;
        for (Map.Entry<String, String> e : vars.entrySet()) {
            if (e.getValue() == null || e.getValue().isEmpty()) {
                String ph = "{{" + e.getKey() + "}}";
                t = t.lines().filter(l -> !l.contains(ph)).collect(Collectors.joining("\n"));
            }
        }
        for (Map.Entry<String, String> e : vars.entrySet()) t = t.replace("{{" + e.getKey() + "}}", e.getValue() == null ? "" : e.getValue());
        return t;
    }

    private void failed(long id, String error) {
        Integer attempts = jdbc.queryForObject("SELECT attempts FROM deliveries WHERE id = ?", Integer.class, id);
        if (attempts == null || attempts >= MAX_ATTEMPTS) { finalFail(id, error); return; }
        // Back off 1, 4 minutes… so a short mail-server outage resolves itself.
        jdbc.update("UPDATE deliveries SET status = 'QUEUED', error = ?, next_attempt_at = ? WHERE id = ?",
                trim(error), Times.plusSeconds(60L * attempts * attempts), id);
    }

    private void finalFail(long id, String error) {
        jdbc.update("UPDATE deliveries SET status = 'FAILED', error = ? WHERE id = ?", trim(error), id);
    }

    private static String trim(String s) { return s == null ? null : s.substring(0, Math.min(500, s.length())); }

    private static void setLong(java.sql.PreparedStatement ps, int i, Long v) throws java.sql.SQLException {
        if (v == null) ps.setNull(i, java.sql.Types.BIGINT); else ps.setLong(i, v);
    }
}
