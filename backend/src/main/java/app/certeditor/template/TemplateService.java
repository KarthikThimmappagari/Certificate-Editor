package app.certeditor.template;

import app.certeditor.auth.Actor;
import app.certeditor.common.ApiException;
import app.certeditor.common.Audit;
import app.certeditor.common.Json;
import app.certeditor.common.Rows;
import app.certeditor.common.Times;
import com.fasterxml.jackson.databind.JsonNode;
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
import java.util.Objects;

/**
 * Templates have one editable draft (on the templates row) and immutable published versions
 * (template_versions). Saving the draft never changes what is issued; only publish() does, by
 * freezing the draft into a new version and pointing the template at it.
 */
@Service
public class TemplateService {
    private static final List<String> CATEGORIES = List.of("participation", "achievement", "completion", "bonafide", "study", "transfer", "other");
    private static final List<String> BROCHURE_CATEGORIES = List.of("flyer", "profile", "handout", "event", "other");

    /** A published version, ready to issue from. */
    public record Version(long id, long templateId, int versionNo, String templateName, List<FieldDef> fields,
                          RenderService.Compiled compiled) { }

    public record DraftInput(String name, String category, String description, String editorMode, JsonNode design, String html,
                             String css, JsonNode page, List<FieldDef> fields, Map<String, Object> testData, Integer revision) { }

    public record PreviewInput(String editorMode, JsonNode design, String html, String css, JsonNode page, List<FieldDef> fields,
                               Map<String, Object> values) { }

    private final JdbcTemplate jdbc;
    private final RenderService render;
    private final FieldValidator validator;
    private final Starters starters;
    private final Audit audit;

    public TemplateService(JdbcTemplate jdbc, RenderService render, FieldValidator validator, Starters starters, Audit audit) {
        this.jdbc = jdbc;
        this.render = render;
        this.validator = validator;
        this.starters = starters;
        this.audit = audit;
    }

    // ------------------------------------------------------------------ read

    public List<Map<String, Object>> list(long ws) { return list(ws, "CERTIFICATE"); }

    /** Templates of one kind: CERTIFICATE or BROCHURE (null: both). */
    public List<Map<String, Object>> list(long ws, String docType) {
        String type = docType == null || docType.isBlank() ? null : docType.toUpperCase();
        List<Map<String, Object>> rows = Rows.out(jdbc.queryForList("SELECT t.id, t.name, t.category, t.description, t.editor_mode, t.doc_type, "
                + "t.draft_updated_at, t.draft_revision, v.version_no AS published_version, v.published_at, v.draft_revision AS published_revision "
                + "FROM templates t LEFT JOIN template_versions v ON v.id = t.published_version_id "
                + "WHERE t.workspace_id = ? AND t.archived = FALSE" + (type == null ? "" : " AND t.doc_type = ?") + " ORDER BY t.name",
                type == null ? new Object[]{ws} : new Object[]{ws, type}));
        for (Map<String, Object> r : rows) r.put("hasUnpublishedChanges", !Objects.equals(r.get("draftRevision"), r.get("publishedRevision")));
        return rows;
    }

    private Map<String, Object> row(long ws, long id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM templates WHERE id = ? AND workspace_id = ? AND archived = FALSE", id, ws);
        if (rows.isEmpty()) throw ApiException.notFound("Template");
        return rows.get(0);
    }

    public Map<String, Object> get(long ws, long id) {
        Map<String, Object> r = row(ws, id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", r.get("id"));
        out.put("name", r.get("name"));
        out.put("category", r.get("category"));
        out.put("docType", r.get("doc_type"));
        out.put("categories", "BROCHURE".equals(r.get("doc_type")) ? BROCHURE_CATEGORIES : CATEGORIES);
        out.put("description", r.get("description"));
        out.put("editorMode", r.get("editor_mode"));
        out.put("design", Json.tree((String) r.get("draft_design")));
        out.put("html", r.get("draft_html"));
        out.put("css", r.get("draft_css"));
        out.put("page", Json.tree((String) r.get("draft_page")));
        out.put("fields", Json.tree((String) r.get("draft_fields")));
        out.put("testData", Json.map((String) r.get("draft_test_data")));
        out.put("revision", r.get("draft_revision"));
        out.put("draftUpdatedAt", Times.iso((java.sql.Timestamp) r.get("draft_updated_at")));
        Object pv = r.get("published_version_id");
        if (pv != null) {
            Map<String, Object> v = jdbc.queryForMap("SELECT version_no, published_at, draft_revision FROM template_versions WHERE id = ?", pv);
            out.put("publishedVersion", v.get("version_no"));
            out.put("publishedAt", Times.iso((java.sql.Timestamp) v.get("published_at")));
            out.put("hasUnpublishedChanges", !Objects.equals(v.get("draft_revision"), r.get("draft_revision")));
        } else {
            out.put("hasUnpublishedChanges", true);
        }
        return out;
    }

    public List<FieldDef> draftFields(long ws, long id) {
        return Json.list((String) row(ws, id).get("draft_fields"), FieldDef.class);
    }

    // ------------------------------------------------------------------ create / save

    @Transactional
    public Map<String, Object> create(Actor actor, long ws, String name, String starterKey, Long duplicateOf) {
        return create(actor, ws, name, starterKey, duplicateOf, null);
    }

    /** {@code docType} BROCHURE makes the blank page a brochure; starters and copies keep their own kind. */
    public Map<String, Object> create(Actor actor, long ws, String name, String starterKey, Long duplicateOf, String requestedType) {
        String design, html = null, css = null, page = null, fields, testData, category, description, mode = "DESIGNER", docType;
        if (duplicateOf != null) {
            Map<String, Object> src = row(ws, duplicateOf);
            design = (String) src.get("draft_design");
            html = (String) src.get("draft_html");
            css = (String) src.get("draft_css");
            page = (String) src.get("draft_page");
            fields = (String) src.get("draft_fields");
            testData = (String) src.get("draft_test_data");
            category = (String) src.get("category");
            description = (String) src.get("description");
            mode = (String) src.get("editor_mode");
            docType = (String) src.get("doc_type");
            if (name == null || name.isBlank()) name = src.get("name") + " (copy)";
        } else {
            Starters.Starter s = starterKey == null || starterKey.isBlank() ? starters.blank() : starters.get(starterKey);
            if (s == null) throw ApiException.notFound("Starter template '" + starterKey + "'");
            design = Json.write(s.design());
            fields = Json.write(s.fields());
            testData = Json.write(s.testData());
            category = s.category();
            description = s.description();
            docType = "blank".equals(s.key()) && "BROCHURE".equalsIgnoreCase(requestedType) ? "BROCHURE" : s.type();
            if ("BROCHURE".equals(docType) && !BROCHURE_CATEGORIES.contains(category)) category = "other";
            if (name == null || name.isBlank()) name = s.name();
        }
        String n = name.trim();
        if (n.length() > 120) throw ApiException.invalid("The template name is too long (120 max).", Map.of("name", "too_long"));
        final String fDesign = design, fHtml = html, fCss = css, fPage = page, fFields = fields, fTest = testData, fCat = category,
                fDesc = description, fMode = mode, fType = docType;
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(c -> {
            PreparedStatement ps = c.prepareStatement("INSERT INTO templates (workspace_id, name, category, description, editor_mode, draft_design, "
                    + "draft_html, draft_css, draft_page, draft_fields, draft_test_data, draft_revision, draft_updated_at, draft_updated_by, created_by, created_at, "
                    + "doc_type) VALUES (?,?,?,?,?,?,?,?,?,?,?,1,?,?,?,?,?)", new String[]{"id"});
            ps.setLong(1, ws);
            ps.setString(2, n);
            ps.setString(3, fCat);
            ps.setString(4, fDesc);
            ps.setString(5, fMode);
            ps.setString(6, fDesign);
            ps.setString(7, fHtml);
            ps.setString(8, fCss);
            ps.setString(9, fPage);
            ps.setString(10, fFields);
            ps.setString(11, fTest);
            ps.setTimestamp(12, Times.now());
            setLong(ps, 13, actor.userId());
            setLong(ps, 14, actor.userId());
            ps.setTimestamp(15, Times.now());
            ps.setString(16, fType);
            return ps;
        }, keys);
        long id = keys.getKey().longValue();
        audit.log(ws, actor, "template.create", "template:" + id, n);
        return get(ws, id);
    }

    /** Saves the draft. Problems that would block publishing are reported but do not stop the save. */
    @Transactional
    public Map<String, Object> saveDraft(Actor actor, long ws, long id, DraftInput in) {
        Map<String, Object> cur = row(ws, id);
        int revision = ((Number) cur.get("draft_revision")).intValue();
        if (in.revision() != null && in.revision() != revision) {
            throw ApiException.conflict("This template was changed by someone else since you opened it. Reload to see their changes.");
        }
        String name = in.name() == null || in.name().isBlank() ? (String) cur.get("name") : in.name().trim();
        if (name.length() > 120) throw ApiException.invalid("The template name is too long (120 max).", Map.of("name", "too_long"));
        String category = in.category() == null ? (String) cur.get("category") : in.category();
        if (!("BROCHURE".equals(cur.get("doc_type")) ? BROCHURE_CATEGORIES : CATEGORIES).contains(category)) category = "other";
        String mode = "HTML".equals(in.editorMode()) ? "HTML" : "DESIGNER";
        List<FieldDef> fields = in.fields() == null ? Json.list((String) cur.get("draft_fields"), FieldDef.class) : in.fields();
        String design = in.design() == null ? (String) cur.get("draft_design") : Json.write(in.design());
        String html = in.html() != null ? in.html() : (String) cur.get("draft_html");
        String css = in.css() != null ? in.css() : (String) cur.get("draft_css");
        String page = in.page() != null ? Json.write(in.page()) : (String) cur.get("draft_page");
        String testData = in.testData() != null ? Json.write(in.testData()) : (String) cur.get("draft_test_data");
        if (design != null && design.length() > 4_000_000) throw ApiException.invalid("The design is too large. Use the image library instead of pasting large images.", null);

        int updated = jdbc.update("UPDATE templates SET name = ?, category = ?, description = ?, editor_mode = ?, draft_design = ?, draft_html = ?, "
                        + "draft_css = ?, draft_page = ?, draft_fields = ?, draft_test_data = ?, draft_revision = draft_revision + 1, "
                        + "draft_updated_at = ?, draft_updated_by = ? WHERE id = ? AND workspace_id = ? AND draft_revision = ?",
                name, category, in.description() == null ? cur.get("description") : in.description(), mode, design, html, css, page,
                Json.write(fields), testData, Times.now(), actor.userId(), id, ws, revision);
        if (updated == 0) throw ApiException.conflict("This template was changed by someone else at the same moment. Reload and try again.");
        Map<String, Object> out = get(ws, id);
        out.put("problems", problems(ws, id));
        return out;
    }

    /** What would stop this draft from being published (empty when it is ready). */
    public List<String> problems(long ws, long id) {
        List<String> problems = new ArrayList<>();
        try {
            prepare(ws, row(ws, id));
        } catch (ApiException e) {
            problems.add(e.getMessage());
            if (e.details() instanceof Map<?, ?> m) m.values().forEach(v -> problems.add(String.valueOf(v)));
        }
        return problems;
    }

    private record Prepared(List<FieldDef> fields, RenderService.Compiled compiled, String mode, JsonNode design, JsonNode page) { }

    private Prepared prepare(long ws, Map<String, Object> r) {
        List<FieldDef> fields = Json.list((String) r.get("draft_fields"), FieldDef.class);
        validator.checkDefinitions(fields);
        String mode = (String) r.get("editor_mode");
        JsonNode design = Json.tree((String) r.get("draft_design"));
        JsonNode page = Json.tree((String) r.get("draft_page"));
        RenderService.Compiled c = render.compile(mode, design, (String) r.get("draft_html"), (String) r.get("draft_css"), page);
        render.checkSyntax(c);
        // A trial render with the test data catches helper errors before anything is issued.
        Map<String, Object> sample = new LinkedHashMap<>(Json.map((String) r.get("draft_test_data")));
        FieldValidator.Result vr = validator.validate(ws, fields, sample);
        Map<String, Object> values = new LinkedHashMap<>(sample);
        values.putAll(vr.values());
        render.html(ws, c, render.model(ws, fields, values, null), "check", true);
        return new Prepared(fields, c, mode, design, page);
    }

    // ------------------------------------------------------------------ publish / versions

    @Transactional
    public Map<String, Object> publish(Actor actor, long ws, long id, String note) {
        Map<String, Object> r = jdbc.queryForList("SELECT * FROM templates WHERE id = ? AND workspace_id = ? AND archived = FALSE FOR UPDATE", id, ws)
                .stream().findFirst().orElseThrow(() -> ApiException.notFound("Template"));
        Prepared p = prepare(ws, r);
        Integer next = jdbc.queryForObject("SELECT COALESCE(MAX(version_no), 0) + 1 FROM template_versions WHERE template_id = ?", Integer.class, id);
        String margin = p.compiled().page().marginString();
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        String n = note == null ? null : note.trim().substring(0, Math.min(300, note.trim().length()));
        jdbc.update(c -> {
            PreparedStatement ps = c.prepareStatement("INSERT INTO template_versions (template_id, workspace_id, version_no, editor_mode, design, "
                    + "source_html, source_css, fields, compiled_html, compiled_css, page_size, orientation, margin, note, draft_revision, published_by, published_at) "
                    + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)", new String[]{"id"});
            ps.setLong(1, id);
            ps.setLong(2, ws);
            ps.setInt(3, next);
            ps.setString(4, p.mode());
            ps.setString(5, (String) r.get("draft_design"));
            ps.setString(6, (String) r.get("draft_html"));
            ps.setString(7, (String) r.get("draft_css"));
            ps.setString(8, Json.write(p.fields()));
            ps.setString(9, p.compiled().html());
            ps.setString(10, p.compiled().css());
            ps.setString(11, p.compiled().page().size());
            ps.setString(12, p.compiled().page().orientation());
            ps.setString(13, margin);
            ps.setString(14, n);
            ps.setInt(15, ((Number) r.get("draft_revision")).intValue());
            setLong(ps, 16, actor.userId());
            ps.setTimestamp(17, Times.now());
            return ps;
        }, keys);
        long versionId = keys.getKey().longValue();
        jdbc.update("UPDATE templates SET published_version_id = ? WHERE id = ?", versionId, id);
        audit.log(ws, actor, "template.publish", "template:" + id, "v" + next + (n == null ? "" : ": " + n));
        Map<String, Object> out = get(ws, id);
        out.put("publishedVersionId", versionId);
        return out;
    }

    public List<Map<String, Object>> versions(long ws, long id) {
        Object current = row(ws, id).get("published_version_id");
        List<Map<String, Object>> rows = Rows.out(jdbc.queryForList("SELECT v.id, v.version_no, v.note, v.published_at, u.name AS published_by_name "
                + "FROM template_versions v LEFT JOIN users u ON u.id = v.published_by WHERE v.template_id = ? AND v.workspace_id = ? "
                + "ORDER BY v.version_no DESC", id, ws));
        rows.forEach(v -> v.put("current", Objects.equals(((Number) v.get("id")).longValue(), current == null ? null : ((Number) current).longValue())));
        return rows;
    }

    /** Copies a published version back into the draft. The live version is unchanged until published again. */
    @Transactional
    public Map<String, Object> restore(Actor actor, long ws, long id, int versionNo) {
        row(ws, id);
        List<Map<String, Object>> v = jdbc.queryForList("SELECT * FROM template_versions WHERE template_id = ? AND workspace_id = ? AND version_no = ?",
                id, ws, versionNo);
        if (v.isEmpty()) throw ApiException.notFound("Version " + versionNo);
        Map<String, Object> s = v.get(0);
        String page = "HTML".equals(s.get("editor_mode")) ? Json.write(Map.of("size", s.get("page_size"), "orientation", s.get("orientation"),
                "margin", s.get("margin"))) : null;
        jdbc.update("UPDATE templates SET editor_mode = ?, draft_design = ?, draft_html = ?, draft_css = ?, draft_page = COALESCE(?, draft_page), "
                        + "draft_fields = ?, draft_revision = draft_revision + 1, draft_updated_at = ?, draft_updated_by = ? WHERE id = ? AND workspace_id = ?",
                s.get("editor_mode"), s.get("design"), s.get("source_html"), s.get("source_css"), page, s.get("fields"), Times.now(),
                actor.userId(), id, ws);
        audit.log(ws, actor, "template.restore", "template:" + id, "v" + versionNo + " -> draft");
        return get(ws, id);
    }

    public void archive(Actor actor, long ws, long id) {
        row(ws, id);
        jdbc.update("UPDATE templates SET archived = TRUE WHERE id = ? AND workspace_id = ?", id, ws);
        audit.log(ws, actor, "template.archive", "template:" + id, null);
    }

    /** The live version of a template, for issuing. */
    public Version published(long ws, long templateId) {
        Map<String, Object> t = row(ws, templateId);
        Object pv = t.get("published_version_id");
        if (pv == null) throw ApiException.conflict("'" + t.get("name") + "' has not been published yet. Publish it before issuing certificates.");
        return version(ws, ((Number) pv).longValue());
    }

    public Version version(long ws, long versionId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT v.*, t.name AS template_name FROM template_versions v JOIN templates t ON t.id = v.template_id "
                + "WHERE v.id = ? AND v.workspace_id = ?", versionId, ws);
        if (rows.isEmpty()) throw ApiException.notFound("Template version");
        Map<String, Object> v = rows.get(0);
        RenderService.Compiled c = new RenderService.Compiled((String) v.get("compiled_html"), (String) v.get("compiled_css"),
                app.certeditor.engine.PageSpec.of((String) v.get("page_size"), (String) v.get("orientation"), (String) v.get("margin")));
        return new Version(versionId, ((Number) v.get("template_id")).longValue(), ((Number) v.get("version_no")).intValue(),
                (String) v.get("template_name"), Json.list((String) v.get("fields"), FieldDef.class), c);
    }

    // ------------------------------------------------------------------ preview

    /** Draft preview from the editor's current (possibly unsaved) state. Never numbers or records anything. */
    public String previewDraft(long ws, long id, PreviewInput in) {
        Map<String, Object> r = row(ws, id);
        List<FieldDef> fields = in.fields() != null ? in.fields() : Json.list((String) r.get("draft_fields"), FieldDef.class);
        RenderService.Compiled c = render.compile("HTML".equals(in.editorMode()) ? "HTML" : "DESIGNER", in.design(), in.html(), in.css(), in.page());
        return previewHtml(ws, fields, c, in.values(), (String) r.get("name"));
    }

    /** Preview of the published version with the issuer's values, before issuing. */
    public String previewPublished(long ws, long id, Map<String, Object> values) {
        Version v = published(ws, id);
        return previewHtml(ws, v.fields(), v.compiled(), values, v.templateName());
    }

    private String previewHtml(long ws, List<FieldDef> fields, RenderService.Compiled c, Map<String, Object> raw, String title) {
        Map<String, Object> values = new LinkedHashMap<>(raw == null ? Map.of() : raw);
        // Lenient: valid values are normalised, invalid ones are shown as typed (missing required ones stay blank).
        values.putAll(validator.validate(ws, fields, values).values());
        fields.stream().filter(f -> "image".equals(f.type())).forEach(f -> {
            Object v = values.get(f.key());
            if (v != null && !String.valueOf(v).startsWith("asset:")) values.put(f.key(), "");
        });
        return render.html(ws, c, render.model(ws, fields, values, null), title + " (preview)", true);
    }

    public byte[] pdf(String html) { return render.pdf(html); }

    /** CSV with the template's field keys as headers and one example row. */
    public String sampleCsv(long ws, long id, boolean published) {
        List<FieldDef> fields = published ? published(ws, id).fields() : draftFields(ws, id);
        Map<String, Object> test = Json.map((String) row(ws, id).get("draft_test_data"));
        StringBuilder sb = new StringBuilder();
        sb.append(String.join(",", fields.stream().map(f -> csv(f.key())).toList())).append("\r\n");
        sb.append(String.join(",", fields.stream().map(f -> csv(example(f, test.get(f.key())))).toList())).append("\r\n");
        return sb.toString();
    }

    static String example(FieldDef f, Object test) {
        if (test != null && !test.toString().isBlank() && !test.toString().startsWith("asset:")) return test.toString();
        return switch (f.type()) {
            case "date" -> "2026-06-30";
            case "number" -> "1";
            case "email" -> "jane.doe@example.com";
            case "select" -> f.options() == null || f.options().isEmpty() ? "" : f.options().get(0);
            case "image" -> "";
            default -> f.labelOrKey();
        };
    }

    static String csv(String v) {
        String s = v == null ? "" : v;
        return s.contains(",") || s.contains("\"") || s.contains("\n") ? "\"" + s.replace("\"", "\"\"") + "\"" : s;
    }

    public List<Map<String, Object>> starterList() { return starters.summaries(); }

    public List<Map<String, Object>> starterList(String docType) {
        String t = docType == null || docType.isBlank() ? "CERTIFICATE" : docType.toUpperCase();
        // The blank page works for both kinds.
        return starters.summaries().stream().filter(s -> t.equals(s.get("docType")) || "blank".equals(s.get("key"))).toList();
    }

    /** Certificates are issued; brochures are exported. Issuing endpoints call this first. */
    public void requireCertificate(long ws, long templateId) {
        String type = jdbc.queryForList("SELECT doc_type FROM templates WHERE id = ? AND workspace_id = ?", String.class, templateId, ws)
                .stream().findFirst().orElseThrow(() -> ApiException.notFound("Template"));
        if ("BROCHURE".equals(type)) throw ApiException.conflict("This is a brochure: export it as a PDF instead of issuing it.");
    }

    public record Export(byte[] pdf, long versionId, int versionNo, String name, String docType) { }

    /**
     * Renders the published version to PDF (no certificate number, no PREVIEW mark) for the
     * library. Values default to the fields' defaults; required fields must be filled.
     */
    public Export export(long ws, long id, Map<String, Object> values) {
        if (row(ws, id).get("published_version_id") == null) throw ApiException.conflict("Publish this brochure before exporting it.");
        Version v = published(ws, id);
        FieldValidator.Result r = validator.validate(ws, v.fields(), values == null ? Map.of() : values);
        if (!r.ok()) throw ApiException.invalid("Some values need attention before exporting.", Map.of("fields", r.errors()));
        String html = render.html(ws, v.compiled(), render.model(ws, v.fields(), r.values(), null), v.templateName(), false);
        String type = jdbc.queryForObject("SELECT doc_type FROM templates WHERE id = ?", String.class, id);
        return new Export(render.pdf(html), v.id(), v.versionNo(), v.templateName(), type);
    }

    private static void setLong(PreparedStatement ps, int i, Long v) throws java.sql.SQLException {
        if (v == null) ps.setNull(i, Types.BIGINT); else ps.setLong(i, v);
    }
}
