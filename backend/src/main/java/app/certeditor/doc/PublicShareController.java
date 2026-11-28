package app.certeditor.doc;

import app.certeditor.asset.AssetService;
import app.certeditor.auth.RateLimiter;
import app.certeditor.common.ApiException;
import app.certeditor.issue.DeliveryService;
import app.certeditor.template.RenderService;
import app.certeditor.workspace.WorkspaceService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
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

import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * No sign-in: the recipient download page behind a share link, and the mail-provider webhook.
 * A share link grants access to one file only while it is active; verification stays at /v/{code}.
 */
@RestController
public class PublicShareController {
    private final ShareService shares;
    private final LinkService links;
    private final WorkspaceService workspaces;
    private final AssetService assets;
    private final RenderService render;
    private final RateLimiter limiter;
    private final DeliveryService deliveries;
    private final JdbcTemplate jdbc;
    private final String webhookSecret;

    public PublicShareController(ShareService shares, LinkService links, WorkspaceService workspaces, AssetService assets, RenderService render,
                                 RateLimiter limiter, DeliveryService deliveries, JdbcTemplate jdbc,
                                 @Value("${app.mail-webhook-secret:}") String webhookSecret) {
        this.shares = shares;
        this.links = links;
        this.workspaces = workspaces;
        this.assets = assets;
        this.render = render;
        this.limiter = limiter;
        this.deliveries = deliveries;
        this.jdbc = jdbc;
        this.webhookSecret = webhookSecret == null ? "" : webhookSecret;
    }

    private ShareService.Resolved resolve(String token, HttpServletRequest req) {
        limiter.check("share:" + req.getRemoteAddr(), 120, 60);
        return shares.resolve(token);
    }

    @GetMapping("/api/public/share/{token}")
    @SuppressWarnings("unchecked")
    public Map<String, Object> describe(@PathVariable String token, HttpServletRequest req) {
        ShareService.Resolved r = resolve(token, req);
        Map<String, Object> out = new LinkedHashMap<>(shares.describe(r));
        Map<String, Object> settings = workspaces.settings(r.workspaceId());
        Map<String, Object> branding = (Map<String, Object>) settings.get("branding");
        Map<String, Object> org = new LinkedHashMap<>();
        org.put("name", branding.getOrDefault("orgName", settings.get("name")));
        org.put("hasLogo", settings.get("logoAssetId") != null);
        org.put("primaryColor", branding.get("primaryColor"));
        out.put("organization", org);
        if (r.type() == ShareService.Target.CERTIFICATE) {
            // The verification page is separate and public; link to it so the recipient (or anyone) can check status.
            boolean verifyOn = Boolean.TRUE.equals(((Map<String, Object>) settings.get("verification")).get("enabled"));
            if (verifyOn) {
                String code = jdbc.queryForObject("SELECT verify_code FROM certificates WHERE id = ?", String.class, r.targetId());
                out.put("verifyUrl", render.verifyUrl(code));
            }
        } else {
            List<Map<String, Object>> refs = new java.util.ArrayList<>(links.forRecipient(r.workspaceId(), LinkService.Owner.DOCUMENT, r.targetId()));
            // A brochure export also carries the references attached to its brochure.
            jdbc.queryForList("SELECT v.template_id FROM documents d JOIN template_versions v ON v.id = d.source_template_version_id WHERE d.id = ?",
                    Long.class, r.targetId()).stream().findFirst()
                    .ifPresent(tid -> refs.addAll(links.forRecipient(r.workspaceId(), LinkService.Owner.TEMPLATE, tid)));
            out.put("references", refs);
        }
        return out;
    }

    @GetMapping("/api/public/share/{token}/file")
    public ResponseEntity<byte[]> file(@PathVariable String token, @RequestParam(defaultValue = "false") boolean inline, HttpServletRequest req) {
        ShareService.Download d = shares.download(resolve(token, req));
        return DocumentController.pdf(d.filename().replaceAll("\\.pdf$", ""), d.bytes(), inline);
    }

    @GetMapping("/api/public/share/{token}/logo")
    public ResponseEntity<byte[]> logo(@PathVariable String token, HttpServletRequest req) {
        ShareService.Resolved r = resolve(token, req);
        Object logo = workspaces.settings(r.workspaceId()).get("logoAssetId");
        if (!(logo instanceof Number n)) throw ApiException.notFound("Logo");
        AssetService.Content c = assets.content(r.workspaceId(), n.longValue());
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(c.contentType()))
                .cacheControl(CacheControl.maxAge(java.time.Duration.ofHours(1))).body(c.bytes());
    }

    /**
     * Delivery events from the mail provider, in a provider-neutral shape:
     * {"ref": "&lt;X-CE-Delivery header value&gt;", "event": "delivered|bounced|dropped|deferred|complained|opened", "detail": "..."}
     * (one object or a list). Requires the X-Webhook-Secret header to equal MAIL_WEBHOOK_SECRET;
     * disabled (404) when no secret is configured.
     */
    @PostMapping("/api/public/mail-events")
    public Map<String, Object> mailEvents(@RequestHeader(value = "X-Webhook-Secret", required = false) String secret, @RequestBody Object body) {
        if (webhookSecret.isBlank()) throw ApiException.notFound("Endpoint");
        if (secret == null || !MessageDigest.isEqual(secret.getBytes(StandardCharsets.UTF_8), webhookSecret.getBytes(StandardCharsets.UTF_8))) {
            throw new ApiException(401, "unauthorized", "Wrong webhook secret.");
        }
        List<?> events = body instanceof List<?> l ? l : List.of(body);
        int matched = 0;
        for (Object o : events) {
            if (o instanceof Map<?, ?> m && deliveries.providerEvent(str(m.get("ref")), str(m.get("event")), str(m.get("detail")))) matched++;
        }
        return Map.of("received", events.size(), "matched", matched);
    }

    private static String str(Object o) { return o == null ? null : o.toString(); }
}
