package app.certeditor.issue;

import app.certeditor.auth.Actor;
import app.certeditor.auth.Mailer;
import app.certeditor.common.ApiException;
import app.certeditor.common.Audit;
import app.certeditor.common.Rows;
import app.certeditor.common.Times;
import app.certeditor.storage.FileStore;
import app.certeditor.template.RenderService;
import app.certeditor.workspace.WorkspaceService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * E-mails issued certificates to recipients. Requests are queued as rows in {@code deliveries} and
 * sent by a background loop, so a slow or failing mail server never blocks issuing, a restart loses
 * nothing, and every attempt is recorded for the sender to see. Failed sends are retried with
 * back-off, up to {@link #MAX_ATTEMPTS} attempts.
 */
@Service
public class DeliveryService {
    private static final Logger log = LoggerFactory.getLogger(DeliveryService.class);
    static final int MAX_ATTEMPTS = 3;
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    private final JdbcTemplate jdbc;
    private final Mailer mailer;
    private final FileStore store;
    private final WorkspaceService workspaces;
    private final RenderService render;
    private final Audit audit;

    public DeliveryService(JdbcTemplate jdbc, Mailer mailer, FileStore store, WorkspaceService workspaces, RenderService render, Audit audit) {
        this.jdbc = jdbc;
        this.mailer = mailer;
        this.store = store;
        this.workspaces = workspaces;
        this.render = render;
        this.audit = audit;
    }

    // ------------------------------------------------------------------ queueing

    /** Queues one certificate for e-mail, to its recipient's address or to {@code override}. */
    public Map<String, Object> sendCertificate(Actor actor, long ws, long certId, String override) {
        Map<String, Object> c = cert(ws, certId);
        if ("REVOKED".equals(c.get("status"))) throw ApiException.conflict("Certificate " + c.get("certificate_no") + " is revoked and cannot be sent.");
        String to = override != null && !override.isBlank() ? override.trim() : (String) c.get("recipient_email");
        if (to == null || to.isBlank()) throw ApiException.invalid("This certificate has no recipient e-mail. Enter an address to send it to.", Map.of("email", "required"));
        if (to.length() > 254 || !EMAIL.matcher(to).matches()) throw ApiException.invalid("'" + to + "' is not a valid e-mail address.", Map.of("email", "invalid"));
        long id = insert(ws, certId, null, to, actor == null ? null : actor.userId());
        audit.log(ws, actor, "certificate.send", "certificate:" + certId, c.get("certificate_no") + " to " + to);
        return delivery(id);
    }

    /**
     * Queues every certificate of a batch that has a recipient e-mail and has not been sent (or is
     * not already on its way). Returns the batch's delivery summary.
     */
    public Map<String, Object> sendJob(Actor actor, long ws, long jobId) {
        List<Map<String, Object>> certs = jdbc.queryForList("SELECT c.id, c.recipient_email FROM certificates c WHERE c.workspace_id = ? AND c.job_id = ? "
                + "AND c.status = 'ISSUED' AND c.recipient_email IS NOT NULL AND NOT EXISTS (SELECT 1 FROM deliveries d WHERE d.certificate_id = c.id "
                + "AND d.status IN ('QUEUED','SENDING','SENT','LOGGED'))", ws, jobId);
        int n = 0;
        for (Map<String, Object> c : certs) {
            String to = (String) c.get("recipient_email");
            if (!EMAIL.matcher(to).matches()) continue;
            insert(ws, ((Number) c.get("id")).longValue(), jobId, to, actor == null ? null : actor.userId());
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
        insert(ws, certId, jobId, email, requestedBy);
    }

    private long insert(long ws, long certId, Long jobId, String to, Long by) {
        org.springframework.jdbc.support.GeneratedKeyHolder keys = new org.springframework.jdbc.support.GeneratedKeyHolder();
        jdbc.update(con -> {
            java.sql.PreparedStatement ps = con.prepareStatement("INSERT INTO deliveries (workspace_id, certificate_id, job_id, email, status, requested_by, "
                    + "created_at, next_attempt_at) VALUES (?,?,?,?,'QUEUED',?,?,?)", new String[]{"id"});
            ps.setLong(1, ws);
            ps.setLong(2, certId);
            if (jobId == null) ps.setNull(3, java.sql.Types.BIGINT); else ps.setLong(3, jobId);
            ps.setString(4, to);
            if (by == null) ps.setNull(5, java.sql.Types.BIGINT); else ps.setLong(5, by);
            ps.setTimestamp(6, Times.now());
            ps.setTimestamp(7, Times.now());
            return ps;
        }, keys);
        return keys.getKey().longValue();
    }

    // ------------------------------------------------------------------ reading

    public List<Map<String, Object>> forCertificate(long ws, long certId) {
        cert(ws, certId);
        return Rows.out(jdbc.queryForList("SELECT id, email, status, attempts, error, created_at, sent_at FROM deliveries "
                + "WHERE workspace_id = ? AND certificate_id = ? ORDER BY id DESC", ws, certId));
    }

    /** Counts per status for a batch, plus issued certificates that have no e-mail address. */
    public Map<String, Object> jobSummary(long ws, long jobId) {
        Map<String, Object> out = new LinkedHashMap<>(Map.of("queued", 0, "sent", 0, "logged", 0, "failed", 0));
        // Latest delivery per certificate, so a failed send that was retried successfully counts as sent.
        jdbc.queryForList("SELECT d.status, COUNT(*) AS n FROM deliveries d WHERE d.workspace_id = ? AND d.job_id = ? "
                + "AND d.id = (SELECT MAX(d2.id) FROM deliveries d2 WHERE d2.certificate_id = d.certificate_id) GROUP BY d.status", ws, jobId)
                .forEach(r -> {
                    String s = ((String) r.get("status")).toLowerCase();
                    String k = "sending".equals(s) ? "queued" : s;
                    out.merge(k, ((Number) r.get("n")).intValue(), (a, b) -> ((Number) a).intValue() + ((Number) b).intValue());
                });
        out.put("noEmail", jdbc.queryForObject("SELECT COUNT(*) FROM certificates WHERE workspace_id = ? AND job_id = ? AND recipient_email IS NULL",
                Integer.class, ws, jobId));
        out.put("failures", Rows.out(jdbc.queryForList("SELECT c.certificate_no, d.email, d.error FROM deliveries d JOIN certificates c ON c.id = d.certificate_id "
                + "WHERE d.workspace_id = ? AND d.job_id = ? AND d.status = 'FAILED' AND d.id = (SELECT MAX(d2.id) FROM deliveries d2 "
                + "WHERE d2.certificate_id = d.certificate_id) ORDER BY c.serial_no LIMIT 100", ws, jobId)));
        return out;
    }

    private Map<String, Object> delivery(long id) {
        return Rows.out(jdbc.queryForMap("SELECT id, certificate_id, email, status, attempts, error, created_at, sent_at FROM deliveries WHERE id = ?", id));
    }

    private Map<String, Object> cert(long ws, long certId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT c.id, c.certificate_no, c.status, c.recipient_email FROM certificates c "
                + "WHERE c.id = ? AND c.workspace_id = ?", certId, ws);
        if (rows.isEmpty()) throw ApiException.notFound("Certificate");
        return rows.get(0);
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
        Map<String, Object> d = jdbc.queryForMap("SELECT d.*, c.certificate_no, c.status AS cert_status, c.recipient_name, c.verify_code, c.pdf_key, "
                + "t.name AS template_name FROM deliveries d JOIN certificates c ON c.id = d.certificate_id JOIN templates t ON t.id = c.template_id "
                + "WHERE d.id = ?", id);
        if (((Number) d.get("attempts")).intValue() > MAX_ATTEMPTS) { finalFail(id, "Gave up after " + MAX_ATTEMPTS + " attempts."); return; }
        if ("REVOKED".equals(d.get("cert_status"))) { finalFail(id, "The certificate was revoked before it was sent."); return; }
        long ws = ((Number) d.get("workspace_id")).longValue();
        Map<String, Object> settings = workspaces.settings(ws);
        Map<String, Object> branding = (Map<String, Object>) settings.get("branding");
        Map<String, Object> delivery = (Map<String, Object>) settings.get("delivery");
        boolean verifyOn = Boolean.TRUE.equals(((Map<String, Object>) settings.get("verification")).get("enabled"));
        String org = String.valueOf(branding.getOrDefault("orgName", settings.get("name")));
        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("name", d.get("recipient_name") == null ? "Recipient" : (String) d.get("recipient_name"));
        vars.put("certificateNo", (String) d.get("certificate_no"));
        vars.put("certificateType", (String) d.get("template_name"));
        vars.put("org", org);
        vars.put("verifyUrl", verifyOn ? render.verifyUrl((String) d.get("verify_code")) : "");
        String subject = fill((String) delivery.get("subject"), vars, verifyOn).replaceAll("[\\r\\n]+", " ");
        String body = fill((String) delivery.get("message"), vars, verifyOn);
        byte[] pdf = Boolean.FALSE.equals(delivery.get("attachPdf")) ? null : store.get((String) d.get("pdf_key"));
        String filename = String.valueOf(d.get("certificate_no")).replaceAll("[^A-Za-z0-9._-]", "_") + ".pdf";
        String replyTo = branding.get("email") instanceof String s && EMAIL.matcher(s).matches() ? s : null;

        Mailer.Result r = mailer.deliver((String) d.get("email"), subject, body, org, replyTo, filename, pdf);
        if ("FAILED".equals(r.status())) { failed(id, r.error()); return; }
        jdbc.update("UPDATE deliveries SET status = ?, error = NULL, sent_at = ? WHERE id = ?", r.status(), Times.now(), id);
    }

    /** Replaces {{placeholders}}; without verification, lines mentioning the verify link are dropped. */
    static String fill(String template, Map<String, String> vars, boolean verifyOn) {
        String t = template == null ? "" : template;
        if (!verifyOn) t = t.lines().filter(l -> !l.contains("{{verifyUrl}}")).collect(Collectors.joining("\n"));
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
}
