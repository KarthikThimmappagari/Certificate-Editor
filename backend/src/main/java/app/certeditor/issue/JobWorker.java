package app.certeditor.issue;

import app.certeditor.common.ApiException;
import app.certeditor.common.Audit;
import app.certeditor.common.Json;
import app.certeditor.common.Times;
import app.certeditor.template.TemplateService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Runs batch jobs in the background. Jobs and their rows are in the database, so a restart loses
 * nothing: a job is claimed with a conditional update (one instance wins), keeps a heartbeat while
 * it runs, and a RUNNING job whose heartbeat stopped is claimed again. Each row is issued with the
 * idempotency key "job-{job}-{row}", so a resumed job never issues a row twice.
 */
@Component
public class JobWorker {
    private static final Logger log = LoggerFactory.getLogger(JobWorker.class);
    private static final long STALE_SECONDS = 120;

    private final JdbcTemplate jdbc;
    private final IssuanceService issuance;
    private final TemplateService templates;
    private final Audit audit;
    private final DeliveryService deliveries;
    private final ExecutorService pool;
    private final AtomicInteger running = new AtomicInteger();
    private final int threads;

    public JobWorker(JdbcTemplate jdbc, IssuanceService issuance, TemplateService templates, Audit audit, DeliveryService deliveries,
                     @Value("${app.issue.worker-threads}") int threads) {
        this.deliveries = deliveries;
        this.jdbc = jdbc;
        this.issuance = issuance;
        this.templates = templates;
        this.audit = audit;
        this.threads = Math.max(1, threads);
        this.pool = Executors.newFixedThreadPool(this.threads, r -> {
            Thread t = new Thread(r, "issue-worker");
            t.setDaemon(true);
            return t;
        });
    }

    @Scheduled(fixedDelay = 1000, initialDelay = 2000)
    public void poll() {
        while (running.get() < threads) {
            Long id = claim();
            if (id == null) return;
            running.incrementAndGet();
            pool.submit(() -> {
                try { run(id); } catch (Exception e) { log.error("Batch job {} stopped", id, e); } finally { running.decrementAndGet(); }
            });
        }
    }

    private Long claim() {
        List<Long> ids = jdbc.queryForList("SELECT id FROM issuance_jobs WHERE status = 'QUEUED' OR (status = 'RUNNING' AND heartbeat_at < ?) "
                + "ORDER BY id LIMIT 5", Long.class, Times.plusSeconds(-STALE_SECONDS));
        for (Long id : ids) {
            int n = jdbc.update("UPDATE issuance_jobs SET status = 'RUNNING', started_at = COALESCE(started_at, ?), heartbeat_at = ? "
                            + "WHERE id = ? AND (status = 'QUEUED' OR (status = 'RUNNING' AND heartbeat_at < ?))",
                    Times.now(), Times.now(), id, Times.plusSeconds(-STALE_SECONDS));
            if (n == 1) return id;
        }
        return null;
    }

    void run(long jobId) {
        Map<String, Object> job = jdbc.queryForMap("SELECT workspace_id, template_version_id, created_by, validity_months, send_email "
                + "FROM issuance_jobs WHERE id = ?", jobId);
        java.time.LocalDate expiresOn = issuance.resolveExpiry(null, job.get("validity_months") == null ? null : ((Number) job.get("validity_months")).intValue());
        boolean sendEmail = Boolean.TRUE.equals(job.get("send_email"));
        long ws = ((Number) job.get("workspace_id")).longValue();
        TemplateService.Version v = templates.version(ws, ((Number) job.get("template_version_id")).longValue());
        Long createdBy = job.get("created_by") == null ? null : ((Number) job.get("created_by")).longValue();
        app.certeditor.auth.Actor actor = createdBy == null ? null : app.certeditor.auth.Actor.user(createdBy, "job", "job");

        List<Map<String, Object>> items = jdbc.queryForList("SELECT id, row_index, field_values, recipient_id FROM job_items "
                + "WHERE job_id = ? AND status = 'PENDING' ORDER BY row_index", jobId);
        for (Map<String, Object> item : items) {
            long itemId = ((Number) item.get("id")).longValue();
            String key = "job-" + jobId + "-" + item.get("row_index");
            try {
                Map<String, Object> values = Json.map((String) item.get("field_values"));
                Long recipientId = item.get("recipient_id") == null ? null : ((Number) item.get("recipient_id")).longValue();
                Map<String, Object> done = issuance.byKeyPublic(ws, key);
                Map<String, Object> cert = done != null ? issuance.view(done)
                        : issuance.issueValidated(actor, ws, v, values, recipientId, key, jobId, expiresOn).certificate();
                long certId = ((Number) cert.get("id")).longValue();
                if (sendEmail) deliveries.queueFromJob(ws, certId, jobId, (String) cert.get("recipientEmail"), createdBy);
                jdbc.update("UPDATE job_items SET status = 'DONE', certificate_id = ?, error = NULL WHERE id = ?", certId, itemId);
            } catch (ApiException e) {
                fail(itemId, e.getMessage());
            } catch (Exception e) {
                log.warn("Batch job {} row {} failed", jobId, item.get("row_index"), e);
                fail(itemId, "Unexpected error: " + e.getClass().getSimpleName());
            }
            progress(jobId, false);
        }
        String status = progress(jobId, true);
        audit.log(ws, null, "job.finish", "job:" + jobId, status);
    }

    private void fail(long itemId, String message) {
        String m = message == null ? "Failed" : message;
        jdbc.update("UPDATE job_items SET status = 'FAILED', error = ? WHERE id = ?", m.substring(0, Math.min(500, m.length())), itemId);
    }

    private String progress(long jobId, boolean finish) {
        Map<String, Object> c = jdbc.queryForMap("SELECT SUM(CASE WHEN status = 'DONE' THEN 1 ELSE 0 END) AS ok, "
                + "SUM(CASE WHEN status = 'FAILED' THEN 1 ELSE 0 END) AS bad FROM job_items WHERE job_id = ?", jobId);
        int ok = c.get("ok") == null ? 0 : ((Number) c.get("ok")).intValue();
        int bad = c.get("bad") == null ? 0 : ((Number) c.get("bad")).intValue();
        if (!finish) {
            jdbc.update("UPDATE issuance_jobs SET succeeded = ?, failed = ?, heartbeat_at = ? WHERE id = ?", ok, bad, Times.now(), jobId);
            return "RUNNING";
        }
        String status = bad == 0 ? "COMPLETED" : "COMPLETED_WITH_ERRORS";
        jdbc.update("UPDATE issuance_jobs SET succeeded = ?, failed = ?, status = ?, finished_at = ?, heartbeat_at = ? WHERE id = ?",
                ok, bad, status, Times.now(), Times.now(), jobId);
        return status;
    }

    @PreDestroy
    public void stop() { pool.shutdown(); }
}
