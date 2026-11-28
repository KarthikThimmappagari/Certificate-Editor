package app.certeditor.template;

import app.certeditor.auth.Actor;
import app.certeditor.workspace.Perm;
import app.certeditor.workspace.WorkspaceAccess;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/w/{ws}/templates")
public class TemplateController {
    private final TemplateService templates;
    private final RenderService render;
    private final WorkspaceAccess access;

    public TemplateController(TemplateService templates, RenderService render, WorkspaceAccess access) {
        this.templates = templates;
        this.render = render;
        this.access = access;
    }

    public record CreateRequest(String name, String starter, Long duplicateOf, String docType) { }
    public record PublishRequest(String note) { }
    public record ValuesRequest(Map<String, Object> values, String format) { }

    @GetMapping("/starters")
    public List<Map<String, Object>> starters(Actor actor, @PathVariable long ws, @RequestParam(required = false) String docType) {
        access.require(actor, ws, Perm.VIEW);
        return templates.starterList(docType);
    }

    @GetMapping
    public List<Map<String, Object>> list(Actor actor, @PathVariable long ws, @RequestParam(required = false) String docType) {
        access.require(actor, ws, Perm.VIEW);
        return templates.list(ws, docType == null ? "CERTIFICATE" : docType);
    }

    @PostMapping
    public Map<String, Object> create(Actor actor, @PathVariable long ws, @RequestBody CreateRequest r) {
        access.require(actor, ws, Perm.EDIT);
        return templates.create(actor, ws, r.name(), r.starter(), r.duplicateOf(), r.docType());
    }

    @GetMapping("/{id}")
    public Map<String, Object> get(Actor actor, @PathVariable long ws, @PathVariable long id) {
        access.require(actor, ws, Perm.VIEW);
        Map<String, Object> t = templates.get(ws, id);
        t.put("problems", templates.problems(ws, id));
        return t;
    }

    @PutMapping("/{id}")
    public Map<String, Object> save(Actor actor, @PathVariable long ws, @PathVariable long id, @RequestBody TemplateService.DraftInput in) {
        access.require(actor, ws, Perm.EDIT);
        return templates.saveDraft(actor, ws, id, in);
    }

    @PostMapping("/{id}/publish")
    public Map<String, Object> publish(Actor actor, @PathVariable long ws, @PathVariable long id, @RequestBody(required = false) PublishRequest r) {
        access.require(actor, ws, Perm.PUBLISH);
        return templates.publish(actor, ws, id, r == null ? null : r.note());
    }

    @GetMapping("/{id}/versions")
    public List<Map<String, Object>> versions(Actor actor, @PathVariable long ws, @PathVariable long id) {
        access.require(actor, ws, Perm.VIEW);
        return templates.versions(ws, id);
    }

    @PostMapping("/{id}/versions/{no}/restore")
    public Map<String, Object> restore(Actor actor, @PathVariable long ws, @PathVariable long id, @PathVariable int no) {
        access.require(actor, ws, Perm.PUBLISH);
        return templates.restore(actor, ws, id, no);
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> archive(Actor actor, @PathVariable long ws, @PathVariable long id) {
        access.require(actor, ws, Perm.EDIT);
        templates.archive(actor, ws, id);
        return Map.of("ok", true);
    }

    /** Draft preview (editor state, may be unsaved). format=pdf for a PDF. No number, nothing recorded. */
    @PostMapping("/{id}/preview")
    public ResponseEntity<byte[]> preview(Actor actor, @PathVariable long ws, @PathVariable long id,
                                          @RequestParam(defaultValue = "html") String format, @RequestBody TemplateService.PreviewInput in) {
        access.require(actor, ws, Perm.EDIT);
        return out(templates.previewDraft(ws, id, in), format);
    }

    /** Preview of the published version with given values (issuers check before issuing). */
    @PostMapping("/{id}/preview-published")
    public ResponseEntity<byte[]> previewPublished(Actor actor, @PathVariable long ws, @PathVariable long id,
                                                   @RequestParam(defaultValue = "html") String format, @RequestBody ValuesRequest r) {
        access.require(actor, ws, Perm.VIEW);
        return out(templates.previewPublished(ws, id, r.values()), format);
    }

    /** The published version's inputs: what the issue form, CSV columns and API values must provide. */
    @GetMapping("/{id}/fields")
    public Map<String, Object> publishedFields(Actor actor, @PathVariable long ws, @PathVariable long id) {
        access.require(actor, ws, Perm.VIEW);
        TemplateService.Version v = templates.published(ws, id);
        return Map.of("templateId", id, "version", v.versionNo(), "fields", v.fields());
    }

    /** The HTML/CSS a design compiles to: the starting point when switching a template to HTML mode. */
    @PostMapping("/{id}/compile")
    public Map<String, Object> compile(Actor actor, @PathVariable long ws, @PathVariable long id, @RequestBody TemplateService.PreviewInput in) {
        access.require(actor, ws, Perm.EDIT);
        templates.get(ws, id);
        RenderService.Compiled c = render.compile("DESIGNER", in.design(), null, null, null);
        return Map.of("html", c.html(), "css", c.css(), "page", Map.of("size", c.page().size(), "orientation", c.page().orientation(),
                "margin", c.page().marginString()));
    }

    @GetMapping(value = "/{id}/sample.csv")
    public ResponseEntity<byte[]> sampleCsv(Actor actor, @PathVariable long ws, @PathVariable long id,
                                            @RequestParam(defaultValue = "true") boolean published) {
        access.require(actor, ws, Perm.VIEW);
        byte[] body = ("﻿" + templates.sampleCsv(ws, id, published)).getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"template-" + id + "-sample.csv\"")
                .contentType(MediaType.parseMediaType("text/csv; charset=utf-8")).body(body);
    }

    private ResponseEntity<byte[]> out(String html, String format) {
        if ("pdf".equalsIgnoreCase(format)) {
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
                    .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"preview.pdf\"").body(templates.pdf(html));
        }
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("text/html; charset=utf-8"))
                .header("Content-Security-Policy", "default-src 'none'; img-src data:; style-src 'unsafe-inline'; sandbox")
                .body(html.getBytes(StandardCharsets.UTF_8));
    }
}
