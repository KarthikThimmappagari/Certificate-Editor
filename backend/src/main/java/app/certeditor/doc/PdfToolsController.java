package app.certeditor.doc;

import app.certeditor.auth.Actor;
import app.certeditor.common.ApiException;
import app.certeditor.workspace.Perm;
import app.certeditor.workspace.WorkspaceAccess;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * PDF tools. Results are saved as new library documents (the source is kept, and linked as the
 * source) or returned for download without saving. Both need permission to edit.
 */
@RestController
public class PdfToolsController {
    private final PdfToolsService tools;
    private final DocumentService documents;
    private final WorkspaceAccess access;

    public PdfToolsController(PdfToolsService tools, DocumentService documents, WorkspaceAccess access) {
        this.tools = tools;
        this.documents = documents;
        this.access = access;
    }

    public record MergeRequest(List<Long> documentIds, String title, Boolean save) { }
    public record SplitRequest(List<String> ranges) { }

    @GetMapping("/api/w/{ws}/documents/{id}/pages/{page}.png")
    public ResponseEntity<byte[]> page(Actor actor, @PathVariable long ws, @PathVariable long id, @PathVariable int page,
                                       @RequestParam(defaultValue = "0.6") double scale) {
        access.require(actor, ws, Perm.VIEW);
        documents.row(ws, id);
        // Stored files never change, so a page image can be cached by the browser.
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).cacheControl(CacheControl.maxAge(java.time.Duration.ofHours(1)).cachePrivate())
                .body(tools.pageImage(ws, id, page, scale));
    }

    @PostMapping("/api/w/{ws}/documents/{id}/transform")
    public ResponseEntity<?> transform(Actor actor, @PathVariable long ws, @PathVariable long id, @RequestBody PdfToolsService.TransformRequest r) {
        access.require(actor, ws, Perm.EDIT);
        Map<String, Object> src = documents.row(ws, id);
        PdfToolsService.Result out = tools.transform(ws, id, r);
        if (!Boolean.TRUE.equals(r.save())) return DocumentController.pdf(src.get("title") + " (edited)", out.bytes(), false);
        boolean version = Boolean.TRUE.equals(r.asNewVersion());
        String title = version ? null : PdfToolsService.title((String) src.get("title"), r.title(), "edited");
        return ResponseEntity.ok(documents.create(actor, ws, out.bytes(),
                new DocumentService.Meta(title, version ? null : (String) src.get("description"), (String) src.get("category"), (String) src.get("tags")),
                new DocumentService.Source("DERIVED", id, null, out.operation(), version ? id : null)));
    }

    @PostMapping("/api/w/{ws}/documents/{id}/split")
    public List<Map<String, Object>> split(Actor actor, @PathVariable long ws, @PathVariable long id, @RequestBody SplitRequest r) {
        access.require(actor, ws, Perm.EDIT);
        Map<String, Object> src = documents.row(ws, id);
        List<Map<String, Object>> created = new ArrayList<>();
        for (PdfToolsService.Result part : tools.split(ws, id, r.ranges())) {
            created.add(documents.create(actor, ws, part.bytes(),
                    new DocumentService.Meta(PdfToolsService.title((String) src.get("title"), null, part.operation().toLowerCase()), null,
                            (String) src.get("category"), (String) src.get("tags")),
                    new DocumentService.Source("DERIVED", id, null, "Split: " + part.operation().toLowerCase(), null)));
        }
        return created;
    }

    @PostMapping("/api/w/{ws}/documents/merge")
    public ResponseEntity<?> merge(Actor actor, @PathVariable long ws, @RequestBody MergeRequest r) {
        access.require(actor, ws, Perm.EDIT);
        if (r.documentIds() == null || r.documentIds().isEmpty()) throw ApiException.badRequest("documentIds is required.");
        Map<String, Object> first = documents.row(ws, r.documentIds().get(0));
        PdfToolsService.Result out = tools.merge(ws, r.documentIds());
        if (!Boolean.TRUE.equals(r.save())) return DocumentController.pdf("merged", out.bytes(), false);
        String title = r.title() == null || r.title().isBlank() ? first.get("title") + " (merged)" : r.title();
        return ResponseEntity.ok(documents.create(actor, ws, out.bytes(), new DocumentService.Meta(title, null, (String) first.get("category"), null),
                new DocumentService.Source("DERIVED", r.documentIds().get(0), null, out.operation(), null)));
    }
}
