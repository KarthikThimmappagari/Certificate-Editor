package app.certeditor.issue;

import app.certeditor.auth.Actor;
import app.certeditor.common.ApiException;
import app.certeditor.common.Audit;
import app.certeditor.common.Json;
import app.certeditor.common.Times;
import app.certeditor.common.Tokens;
import app.certeditor.storage.FileStore;
import app.certeditor.template.FieldDef;
import app.certeditor.template.FieldValidator;
import app.certeditor.template.RenderService;
import app.certeditor.template.TemplateService;
import app.certeditor.workspace.WorkspaceService;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.PreparedStatement;
import java.sql.Types;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Issuing: validate → number → render → store the PDF → record. The web form, batch jobs and the
 * API all end in {@link #issueValidated}, after {@link FieldValidator} has checked the values.
 *
 * <p>Retries are safe: a request carries an idempotency key, stored on the certificate under a
 * unique constraint. Repeating a request returns the certificate issued the first time.
 * Certificate numbers come from a per-workspace counter (a locked row update), so they are unique
 * within the workspace; a render failure after a number was taken leaves a gap rather than a reuse.
 */
@Service
public class IssuanceService {
    public record Issued(Map<String, Object> certificate, boolean replayed) { }

    private final JdbcTemplate jdbc;
    private final TemplateService templates;
    private final FieldValidator validator;
    private final RenderService render;
    private final WorkspaceService workspaces;
    private final FileStore store;
    private final Audit audit;
    private final TransactionTemplate tx;
    private final app.certeditor.auth.Mailer mailer;

    public IssuanceService(JdbcTemplate jdbc, TemplateService templates, FieldValidator validator, RenderService render,
                           WorkspaceService workspaces, FileStore store, Audit audit, PlatformTransactionManager txm,
                           app.certeditor.auth.Mailer mailer) {
        this.mailer = mailer;
        this.jdbc = jdbc;
        this.templates = templates;
        this.validator = validator;
        this.render = render;
        this.workspaces = workspaces;
        this.store = store;
        this.audit = audit;
        this.tx = new TransactionTemplate(txm);
        this.tx.setPropagationBehavior(TransactionTemplate.PROPAGATION_REQUIRES_NEW);
    }

    // ------------------------------------------------------------------ single

    public Issued issueOne(Actor actor, long ws, long templateId, Map<String, Object> input, Long recipientId, String idempotencyKey) {
        return issueOne(actor, ws, templateId, input, recipientId, idempotencyKey, null);
    }

    public Issued issueOne(Actor actor, long ws, long templateId, Map<String, Object> input, Long recipientId, String idempotencyKey, LocalDate expiresOn) {
        templates.requireCertificate(ws, templateId);
        TemplateService.Version v = templates.published(ws, templateId);
        if (recipientId != null) requireRecipient(ws, recipientId);
        String key = cleanKey(idempotencyKey);
        FieldValidator.Result r = validator.validate(ws, v.fields(), input);
        if (!r.ok()) throw ApiException.invalid("Some values need attention. Nothing was issued.", Map.of("fields", r.errors()));
        if (key != null) {
            Map<String, Object> existing = byKey(ws, key);
            if (existing != null) return replay(existing, templateId, hash(templateId, r.values()));
        }
        return issueValidated(actor, ws, v, r.values(), recipientId, key, null, expiresOn);
    }

    /**
     * The expiry for a new certificate: an explicit date (must be after today) or a number of
     * months from today (1-120). Both empty means the certificate does not expire.
     */
    public LocalDate resolveExpiry(String expiresOn, Integer validityMonths) {
        if (expiresOn != null && !expiresOn.isBlank()) {
            LocalDate d = FieldValidator.parseDate(expiresOn.trim());
            if (d == null) throw ApiException.invalid("The expiry date is not a date (use YYYY-MM-DD).", Map.of("expiresOn", "invalid"));
            if (!d.isAfter(render.today())) throw ApiException.invalid("The expiry date must be after today.", Map.of("expiresOn", "past"));
            return d;
        }
        if (validityMonths == null || validityMonths == 0) return null;
        if (validityMonths < 1 || validityMonths > 120) throw ApiException.invalid("Validity must be between 1 and 120 months.", Map.of("validityMonths", "range"));
        return render.today().plusMonths(validityMonths);
    }

    private Issued replay(Map<String, Object> existing, long templateId, String valuesHash) {
        boolean same = ((Number) existing.get("template_id")).longValue() == templateId && valuesHash.equals(existing.get("values_hash"));
        if (!same) throw ApiException.conflict("This Idempotency-Key was already used for a different certificate. Use a new key for a new request.");
        return new Issued(view(existing), true);
    }

    Issued issueValidated(Actor actor, long ws, TemplateService.Version v, Map<String, Object> values, Long recipientId, String key, Long jobId,
                          LocalDate expiresOn) {
        String valuesHash = hash(v.templateId(), values);
        Map<String, Object> settings = workspaces.settings(ws);
        @SuppressWarnings("unchecked") Map<String, Object> numbering = (Map<String, Object>) settings.get("numbering");
        long serial = tx.execute(s -> {
            jdbc.update("UPDATE workspaces SET cert_seq = cert_seq + 1 WHERE id = ?", ws);
            return jdbc.queryForObject("SELECT cert_seq FROM workspaces WHERE id = ?", Long.class, ws);
        });
        LocalDate date = render.today();
        String number = String.valueOf(numbering.getOrDefault("prefix", ""))
                + (Boolean.TRUE.equals(numbering.get("includeYear")) ? date.getYear() + "-" : "")
                + String.format("%0" + ((Number) numbering.getOrDefault("padding", 5)).intValue() + "d", serial);
        String code = Tokens.code(16);

        String html = render.html(ws, v.compiled(), render.model(ws, v.fields(), values, new RenderService.CertInfo(number, date, code, expiresOn)),
                v.templateName() + " " + number, false);
        byte[] pdf = render.pdf(html);
        String pdfKey = "ws/" + ws + "/certificates/" + UUID.randomUUID() + ".pdf";
        store.put(pdfKey, pdf, "application/pdf");

        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        try {
            jdbc.update(c -> {
                PreparedStatement ps = c.prepareStatement("INSERT INTO certificates (workspace_id, template_id, template_version_id, job_id, recipient_id, "
                        + "serial_no, certificate_no, verify_code, field_values, values_hash, recipient_name, recipient_email, pdf_key, pdf_sha256, pdf_size, "
                        + "status, idempotency_key, issued_by, issued_at, expires_on) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'ISSUED',?,?,?,?)", new String[]{"id"});
                ps.setLong(1, ws);
                ps.setLong(2, v.templateId());
                ps.setLong(3, v.id());
                setLong(ps, 4, jobId);
                setLong(ps, 5, recipientId);
                ps.setLong(6, serial);
                ps.setString(7, number);
                ps.setString(8, code);
                ps.setString(9, Json.write(values));
                ps.setString(10, valuesHash);
                ps.setString(11, trim(recipientName(v.fields(), values), 200));
                ps.setString(12, trim(recipientEmail(v.fields(), values), 254));
                ps.setString(13, pdfKey);
                ps.setString(14, Tokens.sha256(pdf));
                ps.setLong(15, pdf.length);
                ps.setString(16, key);
                setLong(ps, 17, actor == null ? null : actor.userId());
                ps.setTimestamp(18, Times.now());
                if (expiresOn == null) ps.setNull(19, Types.DATE); else ps.setDate(19, java.sql.Date.valueOf(expiresOn));
                return ps;
            }, keys);
        } catch (DuplicateKeyException race) {
            // The same request is being issued concurrently and the other one won: return it.
            store.delete(pdfKey);
            Map<String, Object> existing = key == null ? null : byKey(ws, key);
            if (existing == null) throw race;
            return replay(existing, v.templateId(), valuesHash);
        }
        long id = keys.getKey().longValue();
        if (jobId == null) audit.log(ws, actor, "certificate.issue", "certificate:" + id, number);
        return new Issued(view(row(ws, id)), false);
    }

    // ------------------------------------------------------------------ batch validation

    /**
     * Validates rows for a batch and flags possible duplicates, both within the batch and against
     * certificates already issued from this template with the same values. Returns one entry per
     * row; nothing is issued.
     */
    public Map<String, Object> validateBatch(long ws, long templateId, List<Map<String, Object>> rows) {
        templates.requireCertificate(ws, templateId);
        TemplateService.Version v = templates.published(ws, templateId);
        return validateRows(ws, v, rows);
    }

    Map<String, Object> validateRows(long ws, TemplateService.Version v, List<Map<String, Object>> rows) {
        if (rows == null || rows.isEmpty()) throw ApiException.badRequest("There are no rows to check.");
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, Integer> firstByHash = new HashMap<>();
        Map<String, Integer> firstByName = new HashMap<>();
        List<String> hashes = new ArrayList<>();
        int invalid = 0, duplicates = 0;
        for (int i = 0; i < rows.size(); i++) {
            FieldValidator.Result r = validator.validate(ws, v.fields(), rows.get(i));
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("index", i);
            e.put("values", r.values());
            e.put("errors", r.errors());
            if (!r.ok()) invalid++;
            String h = hash(v.templateId(), r.values());
            hashes.add(h);
            Integer prev = firstByHash.putIfAbsent(h, i);
            String person = (String.valueOf(recipientName(v.fields(), r.values())) + "|" + recipientEmail(v.fields(), r.values())).toLowerCase();
            Integer prevPerson = person.equals("null|null") ? null : firstByName.putIfAbsent(person, i);
            if (prev != null) e.put("duplicateOfRow", prev);
            else if (prevPerson != null) e.put("samePersonAsRow", prevPerson);
            out.add(e);
        }
        if (!hashes.isEmpty()) {
            Map<String, String> issued = new HashMap<>();
            for (int from = 0; from < hashes.size(); from += 500) {
                List<String> chunk = hashes.subList(from, Math.min(hashes.size(), from + 500));
                String in = String.join(",", chunk.stream().map(x -> "?").toList());
                List<Object> args = new ArrayList<>(List.of(ws, v.templateId(), java.sql.Date.valueOf(render.today())));
                args.addAll(chunk);
                // Expired certificates do not count: issuing them again is a renewal, not a duplicate.
                jdbc.queryForList("SELECT values_hash, certificate_no FROM certificates WHERE workspace_id = ? AND template_id = ? AND status = 'ISSUED' "
                        + "AND (expires_on IS NULL OR expires_on >= ?) AND values_hash IN (" + in + ")", args.toArray()).forEach(m -> issued.put((String) m.get("values_hash"), (String) m.get("certificate_no")));
            }
            for (int i = 0; i < out.size(); i++) {
                String no = issued.get(hashes.get(i));
                if (no != null) out.get(i).put("alreadyIssuedAs", no);
            }
        }
        for (Map<String, Object> e : out) if (e.containsKey("duplicateOfRow") || e.containsKey("alreadyIssuedAs")) duplicates++;
        return Map.of("rows", out, "total", rows.size(), "invalid", invalid, "duplicates", duplicates,
                "fields", v.fields(), "templateVersion", v.versionNo());
    }

    // ------------------------------------------------------------------ jobs

    public record JobRow(Map<String, Object> values, Long recipientId) { }

    /**
     * Creates a batch job. All rows must be valid (same rules as single issue); otherwise nothing is
     * queued and the row errors are returned. Repeating the call with the same idempotency key
     * returns the existing job instead of issuing again.
     */
    public Map<String, Object> createJob(Actor actor, long ws, long templateId, List<JobRow> rows, String idempotencyKey, int maxRows) {
        return createJob(actor, ws, templateId, rows, idempotencyKey, maxRows, null, false);
    }

    /**
     * As above, with batch options: certificates expire {@code validityMonths} after issue (null =
     * never) and, with {@code sendEmail}, are e-mailed to their recipients as they are issued. When
     * the workspace requires approval the job waits in PENDING_APPROVAL until an owner approves it.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> createJob(Actor actor, long ws, long templateId, List<JobRow> rows, String idempotencyKey, int maxRows,
                                         Integer validityMonths, boolean sendEmail) {
        templates.requireCertificate(ws, templateId);
        resolveExpiry(null, validityMonths);   // range check only; the date is set when each row is issued
        boolean needsApproval = Boolean.TRUE.equals(((Map<String, Object>) workspaces.settings(ws).get("approval")).get("requireForBatches"));
        String key = cleanKey(idempotencyKey);
        if (key == null) throw ApiException.badRequest("Send an Idempotency-Key header (any unique string, e.g. a UUID) so a retried request cannot issue twice.");
        Map<String, Object> existing = jdbc.queryForList("SELECT id, template_id FROM issuance_jobs WHERE workspace_id = ? AND idempotency_key = ?", ws, key)
                .stream().findFirst().orElse(null);
        if (existing != null) {
            if (((Number) existing.get("template_id")).longValue() != templateId) {
                throw ApiException.conflict("This Idempotency-Key was already used for another batch. Use a new key.");
            }
            Map<String, Object> job = job(ws, ((Number) existing.get("id")).longValue());
            job.put("replayed", true);
            return job;
        }
        if (rows == null || rows.isEmpty()) throw ApiException.badRequest("The batch has no rows.");
        if (rows.size() > maxRows) throw ApiException.invalid("A batch can have up to " + maxRows + " rows. Split the file.", null);
        TemplateService.Version v = templates.published(ws, templateId);
        for (JobRow r : rows) if (r.recipientId() != null) requireRecipient(ws, r.recipientId());
        Map<String, Object> check = validateRows(ws, v, rows.stream().map(r -> r.values() == null ? Map.<String, Object>of() : r.values()).toList());
        @SuppressWarnings("unchecked") List<Map<String, Object>> checked = (List<Map<String, Object>>) check.get("rows");
        List<Map<String, Object>> bad = checked.stream().filter(e -> !((Map<?, ?>) e.get("errors")).isEmpty())
                .map(e -> Map.of("index", e.get("index"), "errors", e.get("errors"))).toList();
        if (!bad.isEmpty()) {
            throw ApiException.invalid(bad.size() + " row(s) have errors. Fix them and submit again; nothing was issued.", Map.of("rows", bad));
        }
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        long jobId;
        try {
            jobId = tx.execute(s -> {
                jdbc.update(c -> {
                    PreparedStatement ps = c.prepareStatement("INSERT INTO issuance_jobs (workspace_id, template_id, template_version_id, idempotency_key, "
                            + "status, total, created_by, created_via, created_at, validity_months, send_email) VALUES (?,?,?,?,?,?,?,?,?,?,?)", new String[]{"id"});
                    ps.setLong(1, ws);
                    ps.setLong(2, templateId);
                    ps.setLong(3, v.id());
                    ps.setString(4, key);
                    ps.setString(5, needsApproval ? "PENDING_APPROVAL" : "QUEUED");
                    ps.setInt(6, rows.size());
                    setLong(ps, 7, actor.userId());
                    ps.setString(8, actor.isApiKey() ? "API" : "WEB");
                    ps.setTimestamp(9, Times.now());
                    if (validityMonths == null || validityMonths == 0) ps.setNull(10, Types.INTEGER); else ps.setInt(10, validityMonths);
                    ps.setBoolean(11, sendEmail);
                    return ps;
                }, keys);
                long id = keys.getKey().longValue();
                List<Object[]> items = new ArrayList<>();
                for (int i = 0; i < rows.size(); i++) {
                    items.add(new Object[]{id, i, Json.write(checked.get(i).get("values")), rows.get(i).recipientId()});
                }
                jdbc.batchUpdate("INSERT INTO job_items (job_id, row_index, field_values, recipient_id, status) VALUES (?,?,?,?,'PENDING')", items);
                return id;
            });
        } catch (DuplicateKeyException race) {
            return createJob(actor, ws, templateId, rows, key, maxRows, validityMonths, sendEmail);
        }
        audit.log(ws, actor, "job.create", "job:" + jobId, rows.size() + " rows, template " + v.templateName() + " v" + v.versionNo()
                + (needsApproval ? ", awaiting approval" : ""));
        if (needsApproval) notifyApprovers(ws, jobId, rows.size(), v.templateName(), actor);
        return job(ws, jobId);
    }

    // ------------------------------------------------------------------ approval

    private void notifyApprovers(long ws, long jobId, int rows, String templateName, Actor actor) {
        String who = actor == null ? "Someone" : actor.label();
        String link = render.verifyUrl("x").replaceFirst("/v/x$", "") + "/w/" + ws + "/history?tab=batches";
        for (String to : workspaces.emailsWith(ws, app.certeditor.workspace.Perm.APPROVE)) {
            if (actor != null && to.equalsIgnoreCase(workspaces.userEmail(actor.userId()))) continue;
            mailer.send(to, "Batch #" + jobId + " is waiting for your approval",
                    who + " submitted batch #" + jobId + " (" + rows + " certificate(s), " + templateName + ").\n\n"
                            + "Nothing is issued until it is approved. Review it here:\n" + link);
        }
    }

    /**
     * Approves a batch waiting for approval; the worker then issues it. The person who submitted a
     * batch cannot approve it (a second pair of eyes is the point of the step).
     */
    public Map<String, Object> approve(Actor actor, long ws, long id, String note) {
        Map<String, Object> j = pendingJob(ws, id);
        if (actor.userId() != null && actor.userId().equals(j.get("createdBy"))) {
            throw ApiException.forbidden("You submitted this batch, so another owner has to approve it.");
        }
        int n = jdbc.update("UPDATE issuance_jobs SET status = 'QUEUED', decided_by = ?, decided_at = ?, decision_note = ? "
                + "WHERE id = ? AND workspace_id = ? AND status = 'PENDING_APPROVAL'", actor.userId(), Times.now(), note(note, false), id, ws);
        if (n != 1) throw ApiException.conflict("This batch is no longer waiting for approval.");
        audit.log(ws, actor, "job.approve", "job:" + id, note(note, false));
        tellSubmitter(j, "Batch #" + id + " was approved", "Your batch #" + id + " was approved by " + actor.label() + " and is being issued.");
        return job(ws, id);
    }

    public Map<String, Object> reject(Actor actor, long ws, long id, String note) {
        Map<String, Object> j = pendingJob(ws, id);
        String why = note(note, true);
        int n = jdbc.update("UPDATE issuance_jobs SET status = 'REJECTED', decided_by = ?, decided_at = ?, decision_note = ?, finished_at = ? "
                + "WHERE id = ? AND workspace_id = ? AND status = 'PENDING_APPROVAL'", actor.userId(), Times.now(), why, Times.now(), id, ws);
        if (n != 1) throw ApiException.conflict("This batch is no longer waiting for approval.");
        audit.log(ws, actor, "job.reject", "job:" + id, why);
        tellSubmitter(j, "Batch #" + id + " was rejected", "Your batch #" + id + " was rejected by " + actor.label() + ".\n\nReason: " + why
                + "\n\nNothing was issued. Correct the file and submit a new batch.");
        return job(ws, id);
    }

    private Map<String, Object> pendingJob(long ws, long id) {
        Map<String, Object> j = job(ws, id);
        if (!"PENDING_APPROVAL".equals(j.get("status"))) throw ApiException.conflict("Batch #" + id + " is not waiting for approval.");
        if (j.get("createdBy") instanceof Number n) j.put("createdBy", n.longValue());
        return j;
    }

    private void tellSubmitter(Map<String, Object> job, String subject, String body) {
        String to = workspaces.userEmail(job.get("createdBy") instanceof Number n ? n.longValue() : null);
        if (to != null) mailer.send(to, subject, body);
    }

    private static String note(String note, boolean required) {
        String n = note == null ? "" : note.trim();
        if (required && n.length() < 3) throw ApiException.invalid("Give a reason (at least 3 characters).", Map.of("note", "required"));
        if (n.length() > 500) throw ApiException.invalid("The note is too long (500 max).", Map.of("note", "too_long"));
        return n.isEmpty() ? null : n;
    }

    /** The rows of a batch as submitted, so an approver can see what will be issued. */
    public Map<String, Object> jobRows(long ws, long id) {
        Map<String, Object> j = job(ws, id);
        List<Map<String, Object>> items = jdbc.queryForList("SELECT row_index, field_values, status, error, certificate_id FROM job_items "
                + "WHERE job_id = ? ORDER BY row_index LIMIT 2000", id);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> it : items) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("rowIndex", it.get("row_index"));
            m.put("values", Json.map((String) it.get("field_values")));
            m.put("status", it.get("status"));
            if (it.get("error") != null) m.put("error", it.get("error"));
            if (it.get("certificate_id") != null) m.put("certificateId", it.get("certificate_id"));
            out.add(m);
        }
        TemplateService.Version v = templates.version(ws, ((Number) j.get("templateVersionId")).longValue());
        return Map.of("job", j, "fields", v.fields(), "rows", out);
    }

    public Map<String, Object> job(long ws, long id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT j.*, t.name AS template_name, v.version_no, u.name AS created_by_name, "
                + "d.name AS decided_by_name FROM issuance_jobs j JOIN templates t ON t.id = j.template_id "
                + "JOIN template_versions v ON v.id = j.template_version_id LEFT JOIN users u ON u.id = j.created_by "
                + "LEFT JOIN users d ON d.id = j.decided_by WHERE j.id = ? AND j.workspace_id = ?", id, ws);
        if (rows.isEmpty()) throw ApiException.notFound("Batch");
        Map<String, Object> j = app.certeditor.common.Rows.out(rows.get(0));
        j.remove("idempotencyKey");
        j.remove("heartbeatAt");
        j.put("errors", app.certeditor.common.Rows.out(jdbc.queryForList("SELECT row_index, error FROM job_items WHERE job_id = ? AND status = 'FAILED' "
                + "ORDER BY row_index LIMIT 200", id)));
        return j;
    }

    public List<Map<String, Object>> jobs(long ws) {
        return app.certeditor.common.Rows.out(jdbc.queryForList("SELECT j.id, j.status, j.total, j.succeeded, j.failed, j.created_at, j.finished_at, "
                + "j.created_via, j.created_by, j.validity_months, j.send_email, j.decision_note, u.name AS created_by_name, t.name AS template_name, v.version_no FROM issuance_jobs j JOIN templates t ON t.id = j.template_id "
                + "JOIN template_versions v ON v.id = j.template_version_id LEFT JOIN users u ON u.id = j.created_by "
                + "WHERE j.workspace_id = ? ORDER BY j.id DESC LIMIT 100", ws));
    }

    public Map<String, Object> retryFailed(Actor actor, long ws, long id) {
        job(ws, id);
        int n = jdbc.update("UPDATE job_items SET status = 'PENDING', error = NULL WHERE job_id = ? AND status = 'FAILED'", id);
        if (n == 0) throw ApiException.conflict("This batch has no failed rows to retry.");
        jdbc.update("UPDATE issuance_jobs SET status = 'QUEUED', finished_at = NULL WHERE id = ? AND workspace_id = ?", id, ws);
        audit.log(ws, actor, "job.retry", "job:" + id, n + " rows");
        return job(ws, id);
    }

    // ------------------------------------------------------------------ certificates

    public Map<String, Object> search(long ws, String q, Long templateId, String status, Long jobId, String from, String to, int page, int size) {
        return search(ws, q, templateId, status, jobId, from, to, null, page, size);
    }

    public Map<String, Object> search(long ws, String q, Long templateId, String status, Long jobId, String from, String to,
                                      Integer expiringWithinDays, int page, int size) {
        Query query = query(ws, q, templateId, status, jobId, from, to, expiringWithinDays);
        int limit = Math.max(1, Math.min(size, 200));
        Integer total = jdbc.queryForObject("SELECT COUNT(*)" + query.where(), Integer.class, query.args());
        List<Map<String, Object>> items = withDisplayStatus(app.certeditor.common.Rows.out(jdbc.queryForList("SELECT c.id, c.certificate_no, "
                + "c.recipient_name, c.recipient_email, c.status, c.issued_at, c.revoked_at, c.expires_on, c.verify_count, c.job_id, c.template_id, "
                + "t.name AS template_name, v.version_no" + query.where() + " ORDER BY c.id DESC LIMIT " + limit + " OFFSET " + Math.max(0, page) * limit,
                query.args())));
        return Map.of("items", items, "total", total == null ? 0 : total);
    }

    private record Query(String where, Object[] args) { }

    private Query query(long ws, String q, Long templateId, String status, Long jobId, String from, String to, Integer expiringWithinDays) {
        StringBuilder where = new StringBuilder(" FROM certificates c JOIN templates t ON t.id = c.template_id "
                + "JOIN template_versions v ON v.id = c.template_version_id WHERE c.workspace_id = ?");
        List<Object> args = new ArrayList<>(List.of(ws));
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim().toLowerCase() + "%";
            where.append(" AND (LOWER(c.certificate_no) LIKE ? OR LOWER(COALESCE(c.recipient_name,'')) LIKE ? OR LOWER(COALESCE(c.recipient_email,'')) LIKE ?)");
            args.addAll(List.of(like, like, like));
        }
        if (templateId != null) { where.append(" AND c.template_id = ?"); args.add(templateId); }
        java.sql.Date today = java.sql.Date.valueOf(render.today());
        String st = status == null ? "" : status.trim().toUpperCase();
        switch (st) {
            case "" -> { }
            case "ISSUED" -> { where.append(" AND c.status = 'ISSUED' AND (c.expires_on IS NULL OR c.expires_on >= ?)"); args.add(today); }
            case "EXPIRED" -> { where.append(" AND c.status = 'ISSUED' AND c.expires_on < ?"); args.add(today); }
            default -> { where.append(" AND c.status = ?"); args.add(st); }
        }
        if (expiringWithinDays != null) {
            // Renewals due: still valid today, expiring within the window.
            where.append(" AND c.status = 'ISSUED' AND c.expires_on >= ? AND c.expires_on <= ?");
            args.add(today);
            args.add(java.sql.Date.valueOf(render.today().plusDays(Math.max(0, Math.min(expiringWithinDays, 3650)))));
        }
        if (jobId != null) { where.append(" AND c.job_id = ?"); args.add(jobId); }
        LocalDate f = from == null || from.isBlank() ? null : FieldValidator.parseDate(from);
        LocalDate t = to == null || to.isBlank() ? null : FieldValidator.parseDate(to);
        if (f != null) { where.append(" AND c.issued_at >= ?"); args.add(java.sql.Timestamp.valueOf(f.atStartOfDay())); }
        if (t != null) { where.append(" AND c.issued_at < ?"); args.add(java.sql.Timestamp.valueOf(t.plusDays(1).atStartOfDay())); }
        return new Query(where.toString(), args.toArray());
    }

    /** ISSUED certificates past their expiry date are shown as EXPIRED (the stored status stays ISSUED). */
    private List<Map<String, Object>> withDisplayStatus(List<Map<String, Object>> items) {
        String today = render.today().toString();
        for (Map<String, Object> m : items) {
            if ("ISSUED".equals(m.get("status")) && m.get("expiresOn") instanceof String e && e.compareTo(today) < 0) m.put("status", "EXPIRED");
        }
        return items;
    }

    // ------------------------------------------------------------------ export

    /**
     * Certificates matching the filters as CSV (up to 20,000 rows): the record columns, then one
     * column per field key. Filtered to one template, the field columns match that template's batch
     * file, so an export of renewals due can be uploaded again as a batch.
     */
    public void exportCsv(long ws, String q, Long templateId, String status, Long jobId, String from, String to, Integer expiringWithinDays,
                          java.io.Writer out) throws java.io.IOException {
        Query query = query(ws, q, templateId, status, jobId, from, to, expiringWithinDays);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT c.certificate_no, c.status, c.recipient_name, c.recipient_email, t.name AS template_name, "
                + "v.version_no, c.issued_at, c.expires_on, c.revoked_at, c.revoke_reason, c.verify_count, c.job_id, c.verify_code, c.field_values"
                + query.where() + " ORDER BY c.id LIMIT 20000", query.args());
        java.util.LinkedHashSet<String> keys = new java.util.LinkedHashSet<>();
        List<Map<String, Object>> values = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> v = Json.map((String) r.get("field_values"));
            keys.addAll(v.keySet());
            values.add(v);
        }
        // Field columns come first under their keys (what the batch upload matches on); the record
        // columns follow with readable names that cannot clash with a field key.
        List<String> head = new ArrayList<>(keys);
        head.addAll(List.of("Certificate number", "Status", "Recipient (record)", "E-mail (record)", "Template", "Template version",
                "Issued at", "Expires on", "Revoked at", "Revoke reason", "Verification scans", "Batch", "Verification link"));
        app.certeditor.common.Csv.row(out, head);
        String today = render.today().toString();
        for (int i = 0; i < rows.size(); i++) {
            Map<String, Object> r = rows.get(i);
            String exp = r.get("expires_on") == null ? "" : r.get("expires_on").toString();
            String st = "ISSUED".equals(r.get("status")) && !exp.isEmpty() && exp.compareTo(today) < 0 ? "EXPIRED" : (String) r.get("status");
            List<Object> line = new ArrayList<>();
            for (String k : keys) {
                Object v = values.get(i).get(k);
                line.add(v instanceof String s && s.startsWith("asset:") ? "" : nz(v));
            }
            line.addAll(List.of(r.get("certificate_no"), st, nz(r.get("recipient_name")), nz(r.get("recipient_email")),
                    r.get("template_name"), r.get("version_no"), Times.iso((java.sql.Timestamp) r.get("issued_at")), exp,
                    nz(Times.iso((java.sql.Timestamp) r.get("revoked_at"))), nz(r.get("revoke_reason")), r.get("verify_count"), nz(r.get("job_id")),
                    render.verifyUrl((String) r.get("verify_code"))));
            app.certeditor.common.Csv.row(out, line);
        }
    }

    private static Object nz(Object o) { return o == null ? "" : o; }

    Map<String, Object> row(long ws, long id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT c.*, t.name AS template_name, v.version_no FROM certificates c "
                + "JOIN templates t ON t.id = c.template_id JOIN template_versions v ON v.id = c.template_version_id WHERE c.id = ? AND c.workspace_id = ?", id, ws);
        if (rows.isEmpty()) throw ApiException.notFound("Certificate");
        return rows.get(0);
    }

    private Map<String, Object> byKey(long ws, String key) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT c.*, t.name AS template_name, v.version_no FROM certificates c "
                + "JOIN templates t ON t.id = c.template_id JOIN template_versions v ON v.id = c.template_version_id "
                + "WHERE c.workspace_id = ? AND c.idempotency_key = ?", ws, key);
        return rows.isEmpty() ? null : rows.get(0);
    }

    Map<String, Object> byKeyPublic(long ws, String key) { return byKey(ws, key); }

    public Map<String, Object> view(Map<String, Object> r) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", r.get("id"));
        out.put("certificateNo", r.get("certificate_no"));
        out.put("status", r.get("status"));
        out.put("templateId", r.get("template_id"));
        out.put("templateName", r.get("template_name"));
        out.put("templateVersion", r.get("version_no"));
        out.put("templateVersionId", r.get("template_version_id"));
        out.put("recipientName", r.get("recipient_name"));
        out.put("recipientEmail", r.get("recipient_email"));
        out.put("recipientId", r.get("recipient_id"));
        out.put("jobId", r.get("job_id"));
        out.put("values", Json.map((String) r.get("field_values")));
        out.put("issuedAt", Times.iso((java.sql.Timestamp) r.get("issued_at")));
        if (r.get("expires_on") != null) {
            String exp = r.get("expires_on").toString();
            out.put("expiresOn", exp);
            if ("ISSUED".equals(r.get("status")) && exp.compareTo(render.today().toString()) < 0) out.put("status", "EXPIRED");
        }
        out.put("verifyCount", r.get("verify_count"));
        if (r.get("last_verified_at") != null) out.put("lastVerifiedAt", Times.iso((java.sql.Timestamp) r.get("last_verified_at")));
        out.put("pdfSha256", r.get("pdf_sha256"));
        out.put("pdfSize", r.get("pdf_size"));
        long ws = ((Number) r.get("workspace_id")).longValue();
        @SuppressWarnings("unchecked") Map<String, Object> verification = (Map<String, Object>) workspaces.settings(ws).get("verification");
        if (Boolean.TRUE.equals(verification.get("enabled"))) out.put("verifyUrl", render.verifyUrl((String) r.get("verify_code")));
        if (r.get("revoked_at") != null) {
            out.put("revokedAt", Times.iso((java.sql.Timestamp) r.get("revoked_at")));
            out.put("revokeReason", r.get("revoke_reason"));
        }
        return out;
    }

    public Map<String, Object> certificate(long ws, long id) { return view(row(ws, id)); }

    public record Pdf(String filename, byte[] bytes) { }

    /** The PDF exactly as issued (reprints never re-render). */
    public Pdf pdf(long ws, long id) {
        Map<String, Object> r = row(ws, id);
        return new Pdf(r.get("certificate_no") + ".pdf", store.get((String) r.get("pdf_key")));
    }

    public Map<String, Object> revoke(Actor actor, long ws, long id, String reason) {
        String why = reason == null ? "" : reason.trim();
        if (why.length() < 3) throw ApiException.invalid("Give a reason for revoking (at least 3 characters).", Map.of("reason", "required"));
        if (why.length() > 500) throw ApiException.invalid("The reason is too long (500 max).", Map.of("reason", "too_long"));
        Map<String, Object> r = row(ws, id);
        if ("REVOKED".equals(r.get("status"))) throw ApiException.conflict("Certificate " + r.get("certificate_no") + " is already revoked.");
        jdbc.update("UPDATE certificates SET status = 'REVOKED', revoked_at = ?, revoked_by = ?, revoke_reason = ? WHERE id = ? AND workspace_id = ? AND status = 'ISSUED'",
                Times.now(), actor.userId(), why, id, ws);
        audit.log(ws, actor, "certificate.revoke", "certificate:" + id, r.get("certificate_no") + ": " + why);
        return certificate(ws, id);
    }

    // ------------------------------------------------------------------ helpers

    private void requireRecipient(long ws, long recipientId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM recipients WHERE id = ? AND workspace_id = ?", Integer.class, recipientId, ws);
        if (n == null || n == 0) throw ApiException.notFound("Recipient " + recipientId);
    }

    static String cleanKey(String key) {
        if (key == null || key.isBlank()) return null;
        String k = key.trim();
        if (k.length() > 100 || !k.matches("^[A-Za-z0-9._:-]+$")) {
            throw ApiException.badRequest("Idempotency-Key must be up to 100 letters, digits or . _ : -");
        }
        return k;
    }

    /** Who the certificate is for: the recipientName field if the template has one, else the first text field. */
    static String recipientName(List<FieldDef> fields, Map<String, Object> values) {
        Object v = values.get("recipientName");
        if (v == null) v = fields.stream().filter(f -> "text".equals(f.type())).map(f -> values.get(f.key())).filter(x -> x != null && !x.toString().isBlank()).findFirst().orElse(null);
        return v == null || v.toString().isBlank() ? null : v.toString();
    }

    static String recipientEmail(List<FieldDef> fields, Map<String, Object> values) {
        Object v = values.get("recipientEmail");
        if (v == null) v = fields.stream().filter(f -> "email".equals(f.type())).map(f -> values.get(f.key())).filter(x -> x != null && !x.toString().isBlank()).findFirst().orElse(null);
        return v == null || v.toString().isBlank() ? null : v.toString();
    }

    static String hash(long templateId, Map<String, Object> values) {
        Map<String, Object> sorted = new TreeMap<>();
        values.forEach((k, val) -> sorted.put(k, val == null ? "" : val.toString().trim().toLowerCase()));
        return Tokens.sha256(templateId + ":" + Json.write(sorted));
    }

    private static String trim(String s, int max) { return s == null ? null : s.substring(0, Math.min(max, s.length())); }

    private static void setLong(PreparedStatement ps, int i, Long v) throws java.sql.SQLException {
        if (v == null) ps.setNull(i, Types.BIGINT); else ps.setLong(i, v);
    }
}
