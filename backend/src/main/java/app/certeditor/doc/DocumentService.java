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
import org.springframework.transaction.annotation.Transactional;

import java.sql.PreparedStatement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The workspace library's stored PDFs. Files are private (served only after a workspace check or
 * through a share link) and immutable: PDF tools and new versions always create a new row and a
 * new file, so originals and issued certificates are never changed.
 */
@Service
public class DocumentService {
    public static final List<String> CATEGORIES = List.of("reference", "policy", "training", "brochure", "certificate", "brand", "form", "other");

    public record Meta(String title, String description, String category, String tags) { }

    public record Source(String kind, Long sourceDocumentId, Long sourceTemplateVersionId, String operation, Long newVersionOf) {
        public static Source upload(Long newVersionOf) { return new Source("UPLOAD", null, null, "Uploaded", newVersionOf); }
    }

    private final JdbcTemplate jdbc;
    private final FileStore store;
    private final Audit audit;
    private final int maxBytes;
    private final int maxPages;

    public DocumentService(JdbcTemplate jdbc, FileStore store, Audit audit,
                           @Value("${app.documents.max-mb:25}") int maxMb, @Value("${app.documents.max-pages:500}") int maxPages) {
        this.jdbc = jdbc;
        this.store = store;
        this.audit = audit;
        this.maxBytes = maxMb * 1024 * 1024;
        this.maxPages = maxPages;
    }

    public int maxPages() { return maxPages; }

    public int maxBytes() { return maxBytes; }

    // ------------------------------------------------------------------ create

    public Map<String, Object> create(Actor actor, long ws, byte[] bytes, Meta meta, Source src) {
        if (bytes == null || bytes.length == 0) throw ApiException.invalid("The file is empty.", Map.of("file", "empty"));
        if (bytes.length > maxBytes) throw ApiException.invalid("PDFs must be " + (maxBytes / 1024 / 1024) + " MB or smaller.", Map.of("file", "too_large"));
        int pages = PdfSupport.pageCount(bytes, maxPages);
        if (src.newVersionOf() != null) {
            // A new version keeps the title, description, category and tags unless new ones are given.
            Map<String, Object> p = row(ws, src.newVersionOf());
            Meta in = meta == null ? new Meta(null, null, null, null) : meta;
            meta = new Meta(blank(in.title()) ? (String) p.get("title") : in.title(), blank(in.description()) ? (String) p.get("description") : in.description(),
                    blank(in.category()) ? (String) p.get("category") : in.category(), blank(in.tags()) ? (String) p.get("tags") : in.tags());
        }
        Meta m = clean(meta);
        Long familyId = null;
        int version = 1;
        if (src.newVersionOf() != null) {
            Map<String, Object> parent = row(ws, src.newVersionOf());
            familyId = ((Number) parent.get("family_id")).longValue();
            version = jdbc.queryForObject("SELECT COALESCE(MAX(version_no), 0) + 1 FROM documents WHERE family_id = ?", Integer.class, familyId);
        }
        String key = "ws/" + ws + "/documents/" + UUID.randomUUID() + ".pdf";
        store.put(key, bytes, "application/pdf");
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        final Long fam = familyId;
        final int ver = version;
        jdbc.update(c -> {
            PreparedStatement ps = c.prepareStatement("INSERT INTO documents (workspace_id, title, description, category, tags, kind, status, family_id, "
                    + "version_no, source_document_id, source_template_version_id, operation, storage_key, content_type, size_bytes, page_count, sha256, "
                    + "created_by, created_at) VALUES (?,?,?,?,?,?,'DRAFT',?,?,?,?,?,?,'application/pdf',?,?,?,?,?)", new String[]{"id"});
            ps.setLong(1, ws);
            ps.setString(2, m.title());
            ps.setString(3, m.description());
            ps.setString(4, m.category());
            ps.setString(5, m.tags());
            ps.setString(6, src.kind());
            setLong(ps, 7, fam);
            ps.setInt(8, ver);
            setLong(ps, 9, src.sourceDocumentId());
            setLong(ps, 10, src.sourceTemplateVersionId());
            ps.setString(11, src.operation() == null ? null : src.operation().substring(0, Math.min(500, src.operation().length())));
            ps.setString(12, key);
            ps.setLong(13, bytes.length);
            ps.setInt(14, pages);
            ps.setString(15, Tokens.sha256(bytes));
            setLong(ps, 16, actor == null ? null : actor.userId());
            ps.setTimestamp(17, Times.now());
            return ps;
        }, keys);
        long id = keys.getKey().longValue();
        if (fam == null) jdbc.update("UPDATE documents SET family_id = ? WHERE id = ?", id, id);
        audit.log(ws, actor, "document." + src.kind().toLowerCase(), "document:" + id, m.title() + " (" + pages + " pages)"
                + (src.operation() == null || "Uploaded".equals(src.operation()) ? "" : ": " + src.operation())
                + (src.newVersionOf() != null ? ", version " + ver : ""));
        return get(ws, id);
    }

    private static boolean blank(String s) { return s == null || s.isBlank(); }

    private static Meta clean(Meta in) {
        String title = in == null || in.title() == null ? "" : in.title().trim();
        if (title.isEmpty()) throw ApiException.invalid("Give the document a title.", Map.of("title", "required"));
        if (title.length() > 200) throw ApiException.invalid("The title is too long (200 max).", Map.of("title", "too_long"));
        String desc = in.description() == null ? null : in.description().trim();
        if (desc != null && desc.length() > 1000) throw ApiException.invalid("The description is too long (1000 max).", Map.of("description", "too_long"));
        String cat = in.category() == null || in.category().isBlank() ? "other" : in.category().trim().toLowerCase();
        if (!CATEGORIES.contains(cat)) throw ApiException.invalid("Category must be one of " + String.join(", ", CATEGORIES) + ".", Map.of("category", "invalid"));
        String tags = in.tags() == null ? null : String.join(", ", java.util.Arrays.stream(in.tags().split(","))
                .map(String::trim).filter(t -> !t.isEmpty()).map(String::toLowerCase).distinct().limit(12).toList());
        if (tags != null && tags.length() > 300) throw ApiException.invalid("Too many tags.", Map.of("tags", "too_long"));
        return new Meta(title, desc == null || desc.isEmpty() ? null : desc, cat, tags == null || tags.isEmpty() ? null : tags);
    }

    // ------------------------------------------------------------------ read

    public Map<String, Object> row(long ws, long id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM documents WHERE id = ? AND workspace_id = ?", id, ws);
        if (rows.isEmpty()) throw ApiException.notFound("Document");
        return rows.get(0);
    }

    public Map<String, Object> get(long ws, long id) {
        Map<String, Object> d = view(row(ws, id));
        d.put("versions", Rows.out(jdbc.queryForList("SELECT d.id, d.version_no, d.status, d.kind, d.page_count, d.operation, d.created_at, u.name AS created_by_name "
                + "FROM documents d LEFT JOIN users u ON u.id = d.created_by WHERE d.workspace_id = ? AND d.family_id = ? ORDER BY d.version_no DESC",
                ws, d.get("familyId"))));
        if (d.get("sourceDocumentId") instanceof Number s) {
            jdbc.queryForList("SELECT id, title, version_no FROM documents WHERE id = ? AND workspace_id = ?", s.longValue(), ws)
                    .stream().findFirst().ifPresent(r -> d.put("source", Rows.out(r)));
        }
        return d;
    }

    private Map<String, Object> view(Map<String, Object> r) {
        Map<String, Object> d = Rows.out(r);
        d.remove("storageKey");
        d.remove("workspaceId");
        return d;
    }

    public byte[] bytes(long ws, long id) { return store.get((String) row(ws, id).get("storage_key")); }

    /**
     * Library search. With {@code approvedOnly}, each document family shows only its approved
     * version, so staff land on the one to use.
     */
    public List<Map<String, Object>> search(long ws, String q, String category, String kind, String status, boolean approvedOnly) {
        StringBuilder sql = new StringBuilder("SELECT d.id, d.title, d.description, d.category, d.tags, d.kind, d.status, d.family_id, d.version_no, "
                + "d.page_count, d.size_bytes, d.created_at, d.approved_at, u.name AS created_by_name FROM documents d LEFT JOIN users u ON u.id = d.created_by "
                + "WHERE d.workspace_id = ?");
        List<Object> args = new ArrayList<>(List.of(ws));
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim().toLowerCase() + "%";
            sql.append(" AND (LOWER(d.title) LIKE ? OR LOWER(COALESCE(d.description,'')) LIKE ? OR LOWER(COALESCE(d.tags,'')) LIKE ?)");
            args.addAll(List.of(like, like, like));
        }
        if (category != null && !category.isBlank()) { sql.append(" AND d.category = ?"); args.add(category); }
        if (kind != null && !kind.isBlank()) { sql.append(" AND d.kind = ?"); args.add(kind.toUpperCase()); }
        if (approvedOnly) sql.append(" AND d.status = 'APPROVED'");
        else if (status != null && !status.isBlank()) { sql.append(" AND d.status = ?"); args.add(status.toUpperCase()); }
        else sql.append(" AND d.status <> 'ARCHIVED'");
        sql.append(" ORDER BY d.title, d.version_no DESC LIMIT 500");
        return Rows.out(jdbc.queryForList(sql.toString(), args.toArray()));
    }

    // ------------------------------------------------------------------ change

    public Map<String, Object> update(Actor actor, long ws, long id, Meta meta) {
        row(ws, id);
        Meta m = clean(meta);
        jdbc.update("UPDATE documents SET title = ?, description = ?, category = ?, tags = ? WHERE id = ? AND workspace_id = ?",
                m.title(), m.description(), m.category(), m.tags(), id, ws);
        audit.log(ws, actor, "document.update", "document:" + id, m.title());
        return get(ws, id);
    }

    /** Marks this version as the approved one; any previously approved version of it is superseded. */
    @Transactional
    public Map<String, Object> approve(Actor actor, long ws, long id) {
        Map<String, Object> r = row(ws, id);
        if ("ARCHIVED".equals(r.get("status"))) throw ApiException.conflict("Restore the document before approving it.");
        jdbc.update("UPDATE documents SET status = 'SUPERSEDED' WHERE workspace_id = ? AND family_id = ? AND status = 'APPROVED' AND id <> ?",
                ws, r.get("family_id"), id);
        jdbc.update("UPDATE documents SET status = 'APPROVED', approved_by = ?, approved_at = ? WHERE id = ?", actor.userId(), Times.now(), id);
        audit.log(ws, actor, "document.approve", "document:" + id, r.get("title") + " v" + r.get("version_no"));
        return get(ws, id);
    }

    public Map<String, Object> archive(Actor actor, long ws, long id, boolean archived) {
        Map<String, Object> r = row(ws, id);
        jdbc.update("UPDATE documents SET status = ? WHERE id = ? AND workspace_id = ?", archived ? "ARCHIVED" : "DRAFT", id, ws);
        audit.log(ws, actor, archived ? "document.archive" : "document.restore", "document:" + id, (String) r.get("title"));
        return get(ws, id);
    }

    private static void setLong(PreparedStatement ps, int i, Long v) throws java.sql.SQLException {
        if (v == null) ps.setNull(i, Types.BIGINT); else ps.setLong(i, v);
    }

    static Map<String, Object> summary(Map<String, Object> d) {
        Map<String, Object> s = new LinkedHashMap<>();
        for (String k : List.of("id", "title", "category", "status", "versionNo", "pageCount")) s.put(k, d.get(k));
        return s;
    }
}
