package app.certeditor.doc;

import app.certeditor.auth.Actor;
import app.certeditor.common.ApiException;
import app.certeditor.common.Rows;
import app.certeditor.issue.DeliveryService;
import app.certeditor.workspace.Perm;
import app.certeditor.workspace.WorkspaceAccess;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Library, documents, references, share links and document e-mails. Every call checks the workspace first. */
@RestController
public class DocumentController {
    private final DocumentService documents;
    private final ShareService shares;
    private final LinkService links;
    private final DeliveryService deliveries;
    private final WorkspaceAccess access;
    private final JdbcTemplate jdbc;
    private final app.certeditor.template.TemplateService templateService;

    public DocumentController(DocumentService documents, ShareService shares, LinkService links, DeliveryService deliveries,
                              WorkspaceAccess access, JdbcTemplate jdbc, app.certeditor.template.TemplateService templateService) {
        this.templateService = templateService;
        this.documents = documents;
        this.shares = shares;
        this.links = links;
        this.deliveries = deliveries;
        this.access = access;
        this.jdbc = jdbc;
    }

    public record MetaRequest(String title, String description, String category, String tags) { }
    public record ArchiveRequest(Boolean archived) { }
    public record LinkRequest(String ownerType, Long ownerId, String label, String url, Long documentId) { }
    public record ShareRequest(String targetType, Long targetId, String label, String email, Integer expiresInDays) { }
    public record SendRequest(String email, String name, String note, Integer expiresInDays) { }
    public record ExportRequest(Map<String, Object> values, String title) { }

    // ------------------------------------------------------------------ library

    /**
     * One search over everything staff reuse: certificate templates, brochures and library PDFs.
     * {@code approved=true} (the default) lists only what is approved for use: published templates
     * and the approved version of each document.
     */
    @GetMapping("/api/w/{ws}/library")
    public Map<String, Object> library(Actor actor, @PathVariable long ws, @RequestParam(required = false) String q,
                                       @RequestParam(required = false) String type, @RequestParam(required = false) String category,
                                       @RequestParam(defaultValue = "true") boolean approved) {
        access.require(actor, ws, Perm.VIEW);
        String t = type == null ? "" : type.toLowerCase();
        List<Map<String, Object>> items = new ArrayList<>();
        if (t.isEmpty() || t.equals("certificate") || t.equals("brochure")) {
            StringBuilder sql = new StringBuilder("SELECT t.id, t.name, t.category, t.description, t.doc_type, t.draft_updated_at, v.version_no, v.published_at "
                    + "FROM templates t LEFT JOIN template_versions v ON v.id = t.published_version_id WHERE t.workspace_id = ? AND t.archived = FALSE");
            List<Object> args = new ArrayList<>(List.of(ws));
            if (!t.isEmpty()) { sql.append(" AND t.doc_type = ?"); args.add(t.toUpperCase()); }
            if (approved) sql.append(" AND t.published_version_id IS NOT NULL");
            if (q != null && !q.isBlank()) {
                sql.append(" AND (LOWER(t.name) LIKE ? OR LOWER(COALESCE(t.description,'')) LIKE ?)");
                args.add("%" + q.trim().toLowerCase() + "%");
                args.add("%" + q.trim().toLowerCase() + "%");
            }
            if (category != null && !category.isBlank()) { sql.append(" AND t.category = ?"); args.add(category); }
            for (Map<String, Object> r : jdbc.queryForList(sql.toString(), args.toArray())) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("itemType", "BROCHURE".equals(r.get("doc_type")) ? "brochure" : "certificate");
                m.put("id", r.get("id"));
                m.put("title", r.get("name"));
                m.put("description", r.get("description"));
                m.put("category", r.get("category"));
                m.put("status", r.get("version_no") == null ? "DRAFT" : "APPROVED");
                m.put("version", r.get("version_no"));
                m.put("updatedAt", app.certeditor.common.Times.iso((java.sql.Timestamp) (r.get("published_at") != null ? r.get("published_at") : r.get("draft_updated_at"))));
                items.add(m);
            }
        }
        if (t.isEmpty() || t.equals("document")) {
            for (Map<String, Object> d : documents.search(ws, q, category, null, null, approved)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("itemType", "document");
                m.put("id", d.get("id"));
                m.put("title", d.get("title"));
                m.put("description", d.get("description"));
                m.put("category", d.get("category"));
                m.put("tags", d.get("tags"));
                m.put("kind", d.get("kind"));
                m.put("status", d.get("status"));
                m.put("version", d.get("versionNo"));
                m.put("pageCount", d.get("pageCount"));
                m.put("updatedAt", d.get("approvedAt") != null ? d.get("approvedAt") : d.get("createdAt"));
                items.add(m);
            }
        }
        items.sort(Comparator.comparing(m -> String.valueOf(m.get("title")).toLowerCase()));
        return Map.of("items", items, "categories", DocumentService.CATEGORIES);
    }

    // ------------------------------------------------------------------ documents

    @GetMapping("/api/w/{ws}/documents")
    public List<Map<String, Object>> list(Actor actor, @PathVariable long ws, @RequestParam(required = false) String q,
                                          @RequestParam(required = false) String category, @RequestParam(required = false) String status) {
        access.require(actor, ws, Perm.VIEW);
        return documents.search(ws, q, category, null, status, false);
    }

    @PostMapping(value = "/api/w/{ws}/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> upload(Actor actor, @PathVariable long ws, @RequestParam("file") MultipartFile file,
                                      @RequestParam(required = false) String title, @RequestParam(required = false) String description,
                                      @RequestParam(required = false) String category, @RequestParam(required = false) String tags,
                                      @RequestParam(required = false) Long newVersionOf) throws IOException {
        access.require(actor, ws, Perm.EDIT);
        if (file.getSize() > documents.maxBytes()) throw ApiException.invalid("PDFs must be " + documents.maxBytes() / 1024 / 1024 + " MB or smaller.", Map.of("file", "too_large"));
        String name = (title == null || title.isBlank()) && newVersionOf == null ? stripExt(file.getOriginalFilename()) : title;
        return documents.create(actor, ws, file.getBytes(), new DocumentService.Meta(name, description, category, tags), DocumentService.Source.upload(newVersionOf));
    }

    static String stripExt(String n) {
        if (n == null || n.isBlank()) return "Untitled document";
        String b = n.replaceAll(".*[/\\\\]", "");
        return b.toLowerCase().endsWith(".pdf") ? b.substring(0, b.length() - 4) : b;
    }

    @GetMapping("/api/w/{ws}/documents/{id}")
    public Map<String, Object> get(Actor actor, @PathVariable long ws, @PathVariable long id) {
        access.require(actor, ws, Perm.VIEW);
        Map<String, Object> d = documents.get(ws, id);
        d.put("links", links.list(ws, LinkService.Owner.DOCUMENT, id));
        return d;
    }

    @GetMapping("/api/w/{ws}/documents/{id}/file")
    public ResponseEntity<byte[]> file(Actor actor, @PathVariable long ws, @PathVariable long id, @RequestParam(defaultValue = "false") boolean inline) {
        access.require(actor, ws, Perm.VIEW);
        Map<String, Object> d = documents.row(ws, id);
        return pdf(String.valueOf(d.get("title")), documents.bytes(ws, id), inline);
    }

    static ResponseEntity<byte[]> pdf(String name, byte[] bytes, boolean inline) {
        ContentDisposition cd = (inline ? ContentDisposition.inline() : ContentDisposition.attachment())
                .filename(name.replaceAll("[\\r\\n\"]", "_") + ".pdf", StandardCharsets.UTF_8).build();
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF).header(HttpHeaders.CONTENT_DISPOSITION, cd.toString()).body(bytes);
    }

    @PutMapping("/api/w/{ws}/documents/{id}")
    public Map<String, Object> update(Actor actor, @PathVariable long ws, @PathVariable long id, @RequestBody MetaRequest r) {
        access.require(actor, ws, Perm.EDIT);
        return documents.update(actor, ws, id, new DocumentService.Meta(r.title(), r.description(), r.category(), r.tags()));
    }

    @PostMapping("/api/w/{ws}/documents/{id}/approve")
    public Map<String, Object> approve(Actor actor, @PathVariable long ws, @PathVariable long id) {
        access.require(actor, ws, Perm.PUBLISH);
        return documents.approve(actor, ws, id);
    }

    @PostMapping("/api/w/{ws}/documents/{id}/archive")
    public Map<String, Object> archive(Actor actor, @PathVariable long ws, @PathVariable long id, @RequestBody(required = false) ArchiveRequest r) {
        access.require(actor, ws, Perm.EDIT);
        return documents.archive(actor, ws, id, r == null || !Boolean.FALSE.equals(r.archived()));
    }

    // ------------------------------------------------------------------ brochure export

    /**
     * Exports a brochure's published version as a PDF into the library (kind EXPORT, linked to the
     * exact version), from where it can be downloaded, approved and shared like any document.
     */
    @PostMapping("/api/w/{ws}/templates/{id}/export")
    public Map<String, Object> export(Actor actor, @PathVariable long ws, @PathVariable long id, @RequestBody(required = false) ExportRequest r) {
        access.require(actor, ws, Perm.VIEW);
        if (!access.can(actor, ws, Perm.EDIT) && !access.can(actor, ws, Perm.SHARE)) {
            throw ApiException.forbidden("Your role is not allowed to export brochures.");
        }
        app.certeditor.template.TemplateService.Export e = templateService.export(ws, id, r == null ? null : r.values());
        if (!"BROCHURE".equals(e.docType())) throw ApiException.conflict("Certificates are issued, not exported. Use Issue certificates.");
        String title = r != null && r.title() != null && !r.title().isBlank() ? r.title() : e.name() + " v" + e.versionNo();
        return documents.create(actor, ws, e.pdf(), new DocumentService.Meta(title, null, "brochure", null),
                new DocumentService.Source("EXPORT", null, e.versionId(), "Exported from brochure version " + e.versionNo(), null));
    }

    // ------------------------------------------------------------------ references

    @GetMapping("/api/w/{ws}/links")
    public List<Map<String, Object>> links(Actor actor, @PathVariable long ws, @RequestParam String ownerType, @RequestParam long ownerId) {
        access.require(actor, ws, Perm.VIEW);
        return links.list(ws, owner(ownerType), ownerId);
    }

    @PostMapping("/api/w/{ws}/links")
    public Map<String, Object> addLink(Actor actor, @PathVariable long ws, @RequestBody LinkRequest r) {
        access.require(actor, ws, Perm.EDIT);
        if (r.ownerId() == null) throw ApiException.badRequest("ownerId is required.");
        return links.add(actor, ws, owner(r.ownerType()), r.ownerId(), r.label(), r.url(), r.documentId());
    }

    @DeleteMapping("/api/w/{ws}/links/{id}")
    public Map<String, Object> removeLink(Actor actor, @PathVariable long ws, @PathVariable long id) {
        access.require(actor, ws, Perm.EDIT);
        links.remove(actor, ws, id);
        return Map.of("removed", id);
    }

    private static LinkService.Owner owner(String s) {
        try { return LinkService.Owner.valueOf(s == null ? "" : s.toUpperCase()); } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("ownerType must be TEMPLATE or DOCUMENT.");
        }
    }

    // ------------------------------------------------------------------ share links

    /** Creates a revocable link; the full URL is returned only in this response. */
    @PostMapping("/api/w/{ws}/shares")
    public Map<String, Object> share(Actor actor, @PathVariable long ws, @RequestBody ShareRequest r) {
        access.require(actor, ws, Perm.SHARE);
        if (r.targetId() == null) throw ApiException.badRequest("targetId is required.");
        ShareService.Created c = shares.create(actor, ws, target(r.targetType()), r.targetId(), r.label(), r.email(), r.expiresInDays(), "LINK");
        Map<String, Object> out = new LinkedHashMap<>(c.link());
        out.put("url", c.url());
        return out;
    }

    @GetMapping("/api/w/{ws}/shares")
    public List<Map<String, Object>> shares(Actor actor, @PathVariable long ws, @RequestParam String targetType, @RequestParam long targetId) {
        access.require(actor, ws, Perm.VIEW);
        return shares.list(ws, target(targetType), targetId);
    }

    @PostMapping("/api/w/{ws}/shares/{id}/revoke")
    public Map<String, Object> revokeShare(Actor actor, @PathVariable long ws, @PathVariable long id) {
        access.require(actor, ws, Perm.VIEW);
        if (!access.can(actor, ws, Perm.SHARE) && !access.can(actor, ws, Perm.REVOKE)) {
            throw ApiException.forbidden("Your role is not allowed to withdraw share links.");
        }
        return shares.revoke(actor, ws, id);
    }

    private static ShareService.Target target(String s) {
        try { return ShareService.Target.valueOf(s == null ? "" : s.toUpperCase()); } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("targetType must be CERTIFICATE or DOCUMENT.");
        }
    }

    // ------------------------------------------------------------------ e-mail

    @PostMapping("/api/w/{ws}/documents/{id}/send")
    public Map<String, Object> send(Actor actor, @PathVariable long ws, @PathVariable long id, @RequestBody SendRequest r) {
        access.require(actor, ws, Perm.SHARE);
        documents.row(ws, id);
        return deliveries.sendDocument(actor, ws, id, r.email(), r.name(), r.note(), r.expiresInDays());
    }

    @GetMapping("/api/w/{ws}/documents/{id}/deliveries")
    public List<Map<String, Object>> deliveries(Actor actor, @PathVariable long ws, @PathVariable long id) {
        access.require(actor, ws, Perm.VIEW);
        documents.row(ws, id);
        return deliveries.forDocument(ws, id);
    }

    @PostMapping("/api/w/{ws}/deliveries/{id}/retry")
    public Map<String, Object> retry(Actor actor, @PathVariable long ws, @PathVariable long id) {
        access.require(actor, ws, Perm.SHARE);
        return deliveries.retry(actor, ws, id);
    }

    static List<Map<String, Object>> out(List<Map<String, Object>> rows) { return Rows.out(rows); }
}
