package app.certeditor.issue;

import app.certeditor.asset.AssetService;
import app.certeditor.auth.RateLimiter;
import app.certeditor.common.ApiException;
import app.certeditor.common.Json;
import app.certeditor.common.Times;
import app.certeditor.template.FieldDef;
import app.certeditor.workspace.WorkspaceService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Public verification (no sign-in): what the QR code on a certificate opens. Shows only the
 * status and the details the workspace chose to disclose; never the PDF or undisclosed fields.
 */
@RestController
public class VerifyController {
    private final JdbcTemplate jdbc;
    private final WorkspaceService workspaces;
    private final AssetService assets;
    private final RateLimiter limiter;

    private final String timezone;

    public VerifyController(JdbcTemplate jdbc, WorkspaceService workspaces, AssetService assets, RateLimiter limiter,
                            @org.springframework.beans.factory.annotation.Value("${app.timezone}") String timezone) {
        this.timezone = timezone;
        this.jdbc = jdbc;
        this.workspaces = workspaces;
        this.assets = assets;
        this.limiter = limiter;
    }

    private Map<String, Object> lookup(String code, HttpServletRequest req) {
        limiter.check("verify:" + req.getRemoteAddr(), 120, 60);
        if (code == null || !code.matches("^[A-Z0-9]{8,40}$")) throw ApiException.notFound("Certificate");
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT c.*, t.name AS template_name, v.fields FROM certificates c "
                + "JOIN templates t ON t.id = c.template_id JOIN template_versions v ON v.id = c.template_version_id WHERE c.verify_code = ?", code);
        if (rows.isEmpty()) throw ApiException.notFound("Certificate");
        Map<String, Object> r = rows.get(0);
        @SuppressWarnings("unchecked") Map<String, Object> verification = (Map<String, Object>)
                workspaces.settings(((Number) r.get("workspace_id")).longValue()).get("verification");
        if (!Boolean.TRUE.equals(verification.get("enabled"))) throw ApiException.notFound("Certificate");
        return r;
    }

    @GetMapping("/api/public/verify/{code}")
    @SuppressWarnings("unchecked")
    public Map<String, Object> verify(@PathVariable String code, HttpServletRequest req) {
        Map<String, Object> r = lookup(code, req);
        long ws = ((Number) r.get("workspace_id")).longValue();
        Map<String, Object> settings = workspaces.settings(ws);
        Map<String, Object> v = (Map<String, Object>) settings.get("verification");
        Map<String, Object> b = (Map<String, Object>) settings.get("branding");
        jdbc.update("UPDATE certificates SET verify_count = verify_count + 1, last_verified_at = ? WHERE id = ?", Times.now(), r.get("id"));
        Map<String, Object> out = new LinkedHashMap<>();
        String status = (String) r.get("status");
        if (r.get("expires_on") != null) {
            String exp = r.get("expires_on").toString();
            out.put("expiresOn", exp);
            if ("ISSUED".equals(status) && exp.compareTo(java.time.LocalDate.now(java.time.ZoneId.of(timezone)).toString()) < 0) status = "EXPIRED";
        }
        out.put("status", status);
        out.put("certificateNo", r.get("certificate_no"));
        Map<String, Object> org = new LinkedHashMap<>();
        org.put("name", b.get("orgName"));
        if (b.get("website") != null && !b.get("website").toString().isBlank()) org.put("website", b.get("website"));
        org.put("hasLogo", settings.get("logoAssetId") != null);
        out.put("organization", org);
        if (Boolean.TRUE.equals(v.get("showIssueDate"))) out.put("issuedOn", Times.iso((Timestamp) r.get("issued_at")).substring(0, 10));
        if (Boolean.TRUE.equals(v.get("showTemplateName"))) out.put("certificateType", r.get("template_name"));
        if (Boolean.TRUE.equals(v.get("showRecipientName"))) out.put("recipientName", r.get("recipient_name"));
        Map<String, Object> values = Json.map((String) r.get("field_values"));
        List<Map<String, Object>> shown = new ArrayList<>();
        for (FieldDef f : Json.list((String) r.get("fields"), FieldDef.class)) {
            if (!f.disclose() || "image".equals(f.type())) continue;
            Object val = values.get(f.key());
            if (val != null && !val.toString().isBlank()) shown.add(Map.of("label", f.labelOrKey(), "value", val));
        }
        out.put("details", shown);
        if (r.get("revoked_at") != null) out.put("revokedOn", Times.iso((Timestamp) r.get("revoked_at")).substring(0, 10));
        return out;
    }

    @GetMapping("/api/public/verify/{code}/logo")
    public ResponseEntity<byte[]> logo(@PathVariable String code, HttpServletRequest req) {
        Map<String, Object> r = lookup(code, req);
        long ws = ((Number) r.get("workspace_id")).longValue();
        Object logo = workspaces.settings(ws).get("logoAssetId");
        if (!(logo instanceof Number n)) throw ApiException.notFound("Logo");
        AssetService.Content c = assets.content(ws, n.longValue());
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(c.contentType()))
                .cacheControl(CacheControl.maxAge(java.time.Duration.ofHours(1))).body(c.bytes());
    }
}
