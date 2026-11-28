package app.certeditor.template;

import app.certeditor.asset.AssetService;
import app.certeditor.common.ApiException;
import app.certeditor.design.DesignCompiler;
import app.certeditor.engine.DocumentAssembler;
import app.certeditor.engine.PageSpec;
import app.certeditor.engine.PdfRenderer;
import app.certeditor.engine.TemplateEngine;
import app.certeditor.workspace.WorkspaceService;
import com.fasterxml.jackson.databind.JsonNode;
import com.github.jknack.handlebars.HandlebarsException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;

/**
 * Turns a template (compiled design or hand-written HTML) plus input values into printable HTML
 * and PDF. Used for draft previews (no certificate number, PREVIEW mark) and for issuing.
 */
@Service
public class RenderService {
    /** A template ready to render: body HTML with placeholders, its CSS and the page. */
    public record Compiled(String html, String css, PageSpec page) { }

    /** What is printed about the certificate itself. Null number = draft preview. */
    public record CertInfo(String number, LocalDate issueDate, String verifyCode, LocalDate expiresOn) {
        public CertInfo(String number, LocalDate issueDate, String verifyCode) { this(number, issueDate, verifyCode, null); }
    }

    private static final String PREVIEW_MARK = "<div style=\"position:absolute;left:0;right:0;top:42%;text-align:center;"
            + "font:bold 64px Arial,sans-serif;color:#d0021b;opacity:0.13;letter-spacing:8px;z-index:9\">PREVIEW</div>";

    private final DesignCompiler compiler;
    private final TemplateEngine engine;
    private final DocumentAssembler assembler;
    private final PdfRenderer pdf;
    private final AssetService assets;
    private final WorkspaceService workspaces;
    private final String publicUrl;
    private final ZoneId zone;

    public RenderService(DesignCompiler compiler, TemplateEngine engine, DocumentAssembler assembler, PdfRenderer pdf,
                         AssetService assets, WorkspaceService workspaces, @Value("${app.public-url}") String publicUrl,
                         @Value("${app.timezone:UTC}") String zone) {
        this.compiler = compiler;
        this.engine = engine;
        this.assembler = assembler;
        this.pdf = pdf;
        this.assets = assets;
        this.workspaces = workspaces;
        this.publicUrl = publicUrl.replaceAll("/+$", "");
        this.zone = ZoneId.of(zone);
    }

    public LocalDate today() { return LocalDate.now(zone); }

    public String verifyUrl(String code) { return publicUrl + "/v/" + code; }

    /** Compiles a designer model, or wraps hand-written HTML. Errors become 422 with the reason. */
    public Compiled compile(String mode, JsonNode design, String html, String css, JsonNode page) {
        if ("HTML".equals(mode)) {
            if (html == null || html.isBlank()) throw ApiException.invalid("The HTML template is empty.", Map.of("html", "required"));
            PageSpec spec = page == null ? new PageSpec("A4", "PORTRAIT", null)
                    : PageSpec.of(page.path("size").asText("A4"), page.path("orientation").asText("PORTRAIT"), page.path("margin").asText("10"));
            return new Compiled(html, css == null ? "" : css, spec);
        }
        if (design == null || !design.isObject()) throw ApiException.invalid("The design is empty.", Map.of("design", "required"));
        try {
            DesignCompiler.Compiled c = compiler.compile(design);
            return new Compiled(c.html(), c.css(), c.page());
        } catch (IllegalArgumentException e) {
            throw ApiException.invalid("The design has a problem: " + e.getMessage(), Map.of("design", e.getMessage()));
        }
    }

    /** Syntax check of the placeholders, so a broken template cannot be published. */
    public void checkSyntax(Compiled c) {
        try {
            engine.compile(c.html());
        } catch (HandlebarsException | IOException e) {
            String msg = e.getMessage() == null ? "invalid template" : e.getMessage().lines().findFirst().orElse("invalid template");
            throw ApiException.invalid("The template has a placeholder error: " + msg, Map.of("template", msg));
        }
    }

    /**
     * The workspace brand kit for templates: {{brand.primaryColor}}, {{brand.tagline}},
     * {{brand.copy.about_us}} (approved text, line breaks kept) and
     * {{brand.signatories.principal.name}} / .title / .signature (image, loaded only if used).
     */
    @SuppressWarnings("unchecked")
    Map<String, Object> brand(long workspaceId, Map<String, Object> settings) {
        Map<String, Object> branding = (Map<String, Object>) settings.get("branding");
        Map<String, Object> kit = (Map<String, Object>) settings.get("brandKit");
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("primaryColor", branding.get("primaryColor"));
        b.put("secondaryColor", kit.get("secondaryColor"));
        b.put("accentColor", kit.get("accentColor"));
        b.put("fontFamily", kit.get("fontFamily"));
        b.put("tagline", kit.get("tagline"));
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map<String, Object> c : (List<Map<String, Object>>) kit.getOrDefault("copy", List.of())) {
            String html = app.certeditor.engine.Html.escape(String.valueOf(c.get("text"))).replace("\r\n", "\n").replace("\n", "<br/>");
            copy.put((String) c.get("key"), new com.github.jknack.handlebars.Handlebars.SafeString(html));
        }
        b.put("copy", copy);
        Map<String, Object> sigs = new LinkedHashMap<>();
        for (Map<String, Object> sg : (List<Map<String, Object>>) kit.getOrDefault("signatories", List.of())) {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("name", sg.get("name"));
            one.put("title", sg.get("title"));
            if (sg.get("signatureAssetId") instanceof Number n) one.put("signature", new LazyDataUri(() -> assets.dataUri(workspaceId, n.longValue())));
            sigs.put((String) sg.get("key"), one);
        }
        b.put("signatories", sigs);
        return b;
    }

    /** A data URI computed the first time a template prints it. */
    static final class LazyDataUri {
        private final java.util.function.Supplier<String> load;
        private String value;
        LazyDataUri(java.util.function.Supplier<String> load) { this.load = load; }
        @Override public synchronized String toString() { if (value == null) value = load.get(); return value; }
    }

    public Map<String, Object> model(long workspaceId, List<FieldDef> fields, Map<String, Object> values, CertInfo cert) {
        Map<String, Object> settings = workspaces.settings(workspaceId);
        @SuppressWarnings("unchecked") Map<String, Object> branding = (Map<String, Object>) settings.get("branding");
        @SuppressWarnings("unchecked") Map<String, Object> verification = (Map<String, Object>) settings.get("verification");

        Map<String, Object> model = new LinkedHashMap<>();
        Map<String, String> types = new HashMap<>();
        fields.forEach(f -> types.put(f.key(), f.type()));
        for (Map.Entry<String, Object> e : values.entrySet()) {
            Object v = e.getValue();
            if ("image".equals(types.get(e.getKey())) && v instanceof String s) {
                Matcher m = AssetService.REF.matcher(s);
                v = m.matches() ? assets.dataUri(workspaceId, Long.parseLong(m.group(1))) : "";
            }
            model.put(e.getKey(), v);
        }

        Map<String, Object> org = new LinkedHashMap<>(branding);
        org.put("name", branding.getOrDefault("orgName", settings.get("name")));
        Object logoId = settings.get("logoAssetId");
        org.put("logoUrl", logoId instanceof Number n ? assets.dataUri(workspaceId, n.longValue()) : "");
        model.put("org", org);
        model.put("brand", brand(workspaceId, settings));

        boolean preview = cert == null || cert.number() == null;
        Map<String, Object> c = new LinkedHashMap<>();
        LocalDate date = cert == null || cert.issueDate() == null ? today() : cert.issueDate();
        c.put("number", preview ? "PREVIEW-00000" : cert.number());
        c.put("issueDate", date.toString());
        c.put("preview", preview);
        // Templates can print {{certificate.expiryDate}}; empty when the certificate does not expire.
        c.put("expiryDate", cert == null || cert.expiresOn() == null ? "" : cert.expiresOn().toString());
        if (Boolean.TRUE.equals(verification.get("enabled"))) {
            c.put("verifyUrl", verifyUrl(preview ? "PREVIEW" : cert.verifyCode()));
        }
        model.put("certificate", c);
        model.put("meta", Map.of("today", today().toString()));
        return model;
    }

    public String html(long workspaceId, Compiled c, Map<String, Object> model, String title, boolean preview) {
        String body;
        Map<String, String> imageCache = new HashMap<>();
        TemplateEngine.ImageSource images = name -> imageCache.computeIfAbsent(name.toLowerCase(), k -> {
            Long id = assets.idByName(workspaceId, name);
            return id == null ? "" : assets.dataUri(workspaceId, id);
        });
        try {
            body = engine.render(c.html(), model, images);
        } catch (HandlebarsException | IOException e) {
            String msg = e.getMessage() == null ? "invalid template" : e.getMessage().lines().findFirst().orElse("invalid template");
            throw ApiException.invalid("The template could not be rendered: " + msg, Map.of("template", msg));
        }
        return assembler.assemble(title, c.page(), c.css(), List.of(body), preview ? PREVIEW_MARK : "");
    }

    public byte[] pdf(String html) {
        try {
            return pdf.toPdf(html);
        } catch (IOException | RuntimeException e) {
            throw new ApiException(422, "pdf_failed", "The PDF could not be produced: " + e.getMessage());
        }
    }
}
