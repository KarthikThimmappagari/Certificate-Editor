package app.certeditor.issue;

import app.certeditor.auth.Actor;
import app.certeditor.storage.FileStore;
import app.certeditor.workspace.Perm;
import app.certeditor.workspace.WorkspaceAccess;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@RestController
public class IssueController {
    private final IssuanceService issuance;
    private final WorkspaceAccess access;
    private final JdbcTemplate jdbc;
    private final FileStore store;
    private final int maxRows;

    public IssueController(IssuanceService issuance, WorkspaceAccess access, JdbcTemplate jdbc, FileStore store,
                           @Value("${app.issue.max-batch-rows}") int maxRows) {
        this.issuance = issuance;
        this.access = access;
        this.jdbc = jdbc;
        this.store = store;
        this.maxRows = maxRows;
    }

    public record IssueRequest(Long templateId, Map<String, Object> values, Long recipientId) { }
    public record ValidateRequest(Long templateId, List<Map<String, Object>> rows) { }
    public record JobRequest(Long templateId, List<IssuanceService.JobRow> rows) { }
    public record RevokeRequest(String reason) { }

    /** Issue one certificate. Send Idempotency-Key so a retry returns the same certificate (200) instead of a new one (201). */
    @PostMapping("/api/w/{ws}/certificates")
    public ResponseEntity<Map<String, Object>> issue(Actor actor, @PathVariable long ws, @RequestBody IssueRequest r,
                                                     @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        access.require(actor, ws, Perm.ISSUE);
        if (r.templateId() == null) throw app.certeditor.common.ApiException.badRequest("templateId is required.");
        IssuanceService.Issued out = issuance.issueOne(actor, ws, r.templateId(), r.values(), r.recipientId(), key);
        return ResponseEntity.status(out.replayed() ? 200 : 201).header("Idempotent-Replayed", String.valueOf(out.replayed())).body(out.certificate());
    }

    @PostMapping("/api/w/{ws}/batches/validate")
    public Map<String, Object> validate(Actor actor, @PathVariable long ws, @RequestBody ValidateRequest r) {
        access.require(actor, ws, Perm.ISSUE);
        if (r.templateId() == null) throw app.certeditor.common.ApiException.badRequest("templateId is required.");
        if (r.rows() != null && r.rows().size() > maxRows) {
            throw app.certeditor.common.ApiException.invalid("A batch can have up to " + maxRows + " rows.", null);
        }
        return issuance.validateBatch(ws, r.templateId(), r.rows());
    }

    @PostMapping("/api/w/{ws}/jobs")
    public ResponseEntity<Map<String, Object>> createJob(Actor actor, @PathVariable long ws, @RequestBody JobRequest r,
                                                         @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        access.require(actor, ws, Perm.ISSUE);
        if (r.templateId() == null) throw app.certeditor.common.ApiException.badRequest("templateId is required.");
        Map<String, Object> job = issuance.createJob(actor, ws, r.templateId(), r.rows(), key, maxRows);
        return ResponseEntity.status(Boolean.TRUE.equals(job.get("replayed")) ? 200 : 202).body(job);
    }

    @GetMapping("/api/w/{ws}/jobs")
    public List<Map<String, Object>> jobs(Actor actor, @PathVariable long ws) {
        access.require(actor, ws, Perm.VIEW);
        return issuance.jobs(ws);
    }

    @GetMapping("/api/w/{ws}/jobs/{id}")
    public Map<String, Object> job(Actor actor, @PathVariable long ws, @PathVariable long id) {
        access.require(actor, ws, Perm.VIEW);
        return issuance.job(ws, id);
    }

    @PostMapping("/api/w/{ws}/jobs/{id}/retry")
    public Map<String, Object> retry(Actor actor, @PathVariable long ws, @PathVariable long id) {
        access.require(actor, ws, Perm.ISSUE);
        return issuance.retryFailed(actor, ws, id);
    }

    /** All PDFs of a batch in one ZIP, streamed (one file at a time in memory). */
    @GetMapping("/api/w/{ws}/jobs/{id}/zip")
    public void zip(Actor actor, @PathVariable long ws, @PathVariable long id, HttpServletResponse res) throws IOException {
        access.require(actor, ws, Perm.VIEW);
        issuance.job(ws, id);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT certificate_no, pdf_key FROM certificates WHERE workspace_id = ? AND job_id = ? "
                + "ORDER BY serial_no", ws, id);
        res.setContentType("application/zip");
        res.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename("batch-" + id + ".zip").build().toString());
        Set<String> names = new HashSet<>();
        try (ZipOutputStream zip = new ZipOutputStream(res.getOutputStream())) {
            for (Map<String, Object> r : rows) {
                String name = safe((String) r.get("certificate_no"));
                for (int n = 2; !names.add(name); n++) name = safe((String) r.get("certificate_no")) + "-" + n;
                zip.putNextEntry(new ZipEntry(name + ".pdf"));
                zip.write(store.get((String) r.get("pdf_key")));
                zip.closeEntry();
            }
        }
    }

    @GetMapping("/api/w/{ws}/certificates")
    public Map<String, Object> search(Actor actor, @PathVariable long ws, @RequestParam(required = false) String q,
                                      @RequestParam(required = false) Long templateId, @RequestParam(required = false) String status,
                                      @RequestParam(required = false) Long jobId, @RequestParam(required = false) String from,
                                      @RequestParam(required = false) String to, @RequestParam(defaultValue = "0") int page,
                                      @RequestParam(defaultValue = "50") int size) {
        access.require(actor, ws, Perm.VIEW);
        return issuance.search(ws, q, templateId, status, jobId, from, to, page, size);
    }

    @GetMapping("/api/w/{ws}/certificates/{id}")
    public Map<String, Object> get(Actor actor, @PathVariable long ws, @PathVariable long id) {
        access.require(actor, ws, Perm.VIEW);
        return issuance.certificate(ws, id);
    }

    @GetMapping("/api/w/{ws}/certificates/{id}/pdf")
    public ResponseEntity<byte[]> pdf(Actor actor, @PathVariable long ws, @PathVariable long id,
                                      @RequestParam(defaultValue = "false") boolean inline) {
        access.require(actor, ws, Perm.VIEW);
        IssuanceService.Pdf pdf = issuance.pdf(ws, id);
        ContentDisposition cd = (inline ? ContentDisposition.inline() : ContentDisposition.attachment())
                .filename(safe(pdf.filename().replace(".pdf", "")) + ".pdf", StandardCharsets.UTF_8).build();
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF).header(HttpHeaders.CONTENT_DISPOSITION, cd.toString()).body(pdf.bytes());
    }

    @PostMapping("/api/w/{ws}/certificates/{id}/revoke")
    public Map<String, Object> revoke(Actor actor, @PathVariable long ws, @PathVariable long id, @RequestBody RevokeRequest r) {
        access.require(actor, ws, Perm.REVOKE);
        return issuance.revoke(actor, ws, id, r.reason());
    }

    private static String safe(String s) { return s == null ? "certificate" : s.replaceAll("[^A-Za-z0-9._-]", "_"); }
}
