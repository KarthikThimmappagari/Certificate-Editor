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

    public IssuanceService(JdbcTemplate jdbc, TemplateService templates, FieldValidator validator, RenderService render,
                           WorkspaceService workspaces, FileStore store, Audit audit, PlatformTransactionManager txm) {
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
        TemplateService.Version v = templates.published(ws, templateId);
        if (recipientId != null) requireRecipient(ws, recipientId);
        String key = cleanKey(idempotencyKey);
        FieldValidator.Result r = validator.validate(ws, v.fields(), input);
        if (!r.ok()) throw ApiException.invalid("Some values need attention. Nothing was issued.", Map.of("fields", r.errors()));
        if (key != null) {
            Map<String, Object> existing = byKey(ws, key);
            if (existing != null) return replay(existing, templateId, hash(templateId, r.values()));
        }
        return issueValidated(actor, ws, v, r.values(), recipientId, key, null);
    }

    private Issued replay(Map<String, Object> existing, long templateId, String valuesHash) {
        boolean same = ((Number) existing.get("template_id")).longValue() == templateId && valuesHash.equals(existing.get("values_hash"));
        if (!same) throw ApiException.conflict("This Idempotency-Key was already used for a different certificate. Use a new key for a new request.");
        return new Issued(view(existing), true);
    }

    Issued issueValidated(Actor actor, long ws, TemplateService.Version v, Map<String, Object> values, Long recipientId, String key, Long jobId) {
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

        String html = render.html(ws, v.compiled(), render.model(ws, v.fields(), values, new RenderService.CertInfo(number, date, code)),
                v.templateName() + " " + number, false);
        byte[] pdf = render.pdf(html);
        String pdfKey = "ws/" + ws + "/certificates/" + UUID.randomUUID() + ".pdf";
        store.put(pdfKey, pdf, "application/pdf");

        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        try {
            jdbc.update(c -> {
                PreparedStatement ps = c.prepareStatement("INSERT INTO certificates (workspace_id, template_id, template_version_id, job_id, recipient_id, "
                        + "serial_no, certificate_no, verify_code, field_values, values_hash, recipient_name, recipient_email, pdf_key, pdf_sha256, pdf_size, "
                        + "status, idempotency_key, issued_by, issued_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'ISSUED',?,?,?)", new String[]{"id"});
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
                List<Object> args = new ArrayList<>(List.of(ws, v.templateId()));
                args.addAll(chunk);
                jdbc.queryForList("SELECT values_hash, certificate_no FROM certificates WHERE workspace_id = ? AND template_id = ? AND status = 'ISSUED' "
                        + "AND values_hash IN (" + in + ")", args.toArray()).forEach(m -> issued.put((String) m.get("values_hash"), (String) m.get("certificate_no")));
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
                            + "status, total, created_by, created_via, created_at) VALUES (?,?,?,?,'QUEUED',?,?,?,?)", new String[]{"id"});
                    ps.setLong(1, ws);
                    ps.setLong(2, templateId);
                    ps.setLong(3, v.id());
                    ps.setString(4, key);
                    ps.setInt(5, rows.size());
                    setLong(ps, 6, actor.userId());
                    ps.setString(7, actor.isApiKey() ? "API" : "WEB");
                    ps.setTimestamp(8, Times.now());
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
            return createJob(actor, ws, templateId, rows, key, maxRows);
        }
        audit.log(ws, actor, "job.create", "job:" + jobId, rows.size() + " rows, template " + v.templateName() + " v" + v.versionNo());
        return job(ws, jobId);
    }

    public Map<String, Object> job(long ws, long id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT j.*, t.name AS template_name, v.version_no FROM issuance_jobs j "
                + "JOIN templates t ON t.id = j.template_id JOIN template_versions v ON v.id = j.template_version_id WHERE j.id = ? AND j.workspace_id = ?", id, ws);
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
                + "j.created_via, t.name AS template_name, v.version_no FROM issuance_jobs j JOIN templates t ON t.id = j.template_id "
                + "JOIN template_versions v ON v.id = j.template_version_id WHERE j.workspace_id = ? ORDER BY j.id DESC LIMIT 100", ws));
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
        StringBuilder where = new StringBuilder(" FROM certificates c JOIN templates t ON t.id = c.template_id "
                + "JOIN template_versions v ON v.id = c.template_version_id WHERE c.workspace_id = ?");
        List<Object> args = new ArrayList<>(List.of(ws));
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim().toLowerCase() + "%";
            where.append(" AND (LOWER(c.certificate_no) LIKE ? OR LOWER(COALESCE(c.recipient_name,'')) LIKE ? OR LOWER(COALESCE(c.recipient_email,'')) LIKE ?)");
            args.addAll(List.of(like, like, like));
        }
        if (templateId != null) { where.append(" AND c.template_id = ?"); args.add(templateId); }
        if (status != null && !status.isBlank()) { where.append(" AND c.status = ?"); args.add(status.toUpperCase()); }
        if (jobId != null) { where.append(" AND c.job_id = ?"); args.add(jobId); }
        LocalDate f = from == null || from.isBlank() ? null : FieldValidator.parseDate(from);
        LocalDate t = to == null || to.isBlank() ? null : FieldValidator.parseDate(to);
        if (f != null) { where.append(" AND c.issued_at >= ?"); args.add(java.sql.Timestamp.valueOf(f.atStartOfDay())); }
        if (t != null) { where.append(" AND c.issued_at < ?"); args.add(java.sql.Timestamp.valueOf(t.plusDays(1).atStartOfDay())); }
        int limit = Math.max(1, Math.min(size, 200));
        Integer total = jdbc.queryForObject("SELECT COUNT(*)" + where, Integer.class, args.toArray());
        List<Map<String, Object>> items = app.certeditor.common.Rows.out(jdbc.queryForList("SELECT c.id, c.certificate_no, c.recipient_name, c.recipient_email, "
                + "c.status, c.issued_at, c.revoked_at, c.job_id, c.template_id, t.name AS template_name, v.version_no" + where
                + " ORDER BY c.id DESC LIMIT " + limit + " OFFSET " + Math.max(0, page) * limit, args.toArray()));
        return Map.of("items", items, "total", total == null ? 0 : total);
    }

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
