package app.certeditor.recipient;

import app.certeditor.auth.Actor;
import app.certeditor.workspace.Perm;
import app.certeditor.workspace.WorkspaceAccess;
import org.springframework.http.MediaType;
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
import java.util.List;
import java.util.Map;

@RestController
public class RecipientController {
    private final RecipientService recipients;
    private final TabularParser parser;
    private final WorkspaceAccess access;

    public RecipientController(RecipientService recipients, TabularParser parser, WorkspaceAccess access) {
        this.recipients = recipients;
        this.parser = parser;
        this.access = access;
    }

    public record ImportRequest(List<RecipientService.Input> rows) { }

    @GetMapping("/api/w/{ws}/recipients")
    public Map<String, Object> search(Actor actor, @PathVariable long ws, @RequestParam(defaultValue = "") String q,
                                      @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        access.require(actor, ws, Perm.VIEW);
        return recipients.search(ws, q, page, size);
    }

    @GetMapping("/api/w/{ws}/recipients/{id}")
    public Map<String, Object> get(Actor actor, @PathVariable long ws, @PathVariable long id) {
        access.require(actor, ws, Perm.VIEW);
        return recipients.get(ws, id);
    }

    @PostMapping("/api/w/{ws}/recipients")
    public Map<String, Object> create(Actor actor, @PathVariable long ws, @RequestBody RecipientService.Input in) {
        access.require(actor, ws, Perm.ISSUE);
        return recipients.create(actor, ws, in);
    }

    @PutMapping("/api/w/{ws}/recipients/{id}")
    public Map<String, Object> update(Actor actor, @PathVariable long ws, @PathVariable long id, @RequestBody RecipientService.Input in) {
        access.require(actor, ws, Perm.ISSUE);
        return recipients.update(actor, ws, id, in);
    }

    @DeleteMapping("/api/w/{ws}/recipients/{id}")
    public Map<String, Object> delete(Actor actor, @PathVariable long ws, @PathVariable long id) {
        access.require(actor, ws, Perm.ISSUE);
        recipients.delete(actor, ws, id);
        return Map.of("ok", true);
    }

    @PostMapping("/api/w/{ws}/recipients/import")
    public Map<String, Object> importRows(Actor actor, @PathVariable long ws, @RequestBody ImportRequest r) {
        access.require(actor, ws, Perm.ISSUE);
        return recipients.importRows(actor, ws, r.rows());
    }

    /** Reads a CSV/XLSX upload into headers and rows; the caller maps columns and submits JSON. */
    @PostMapping(value = "/api/w/{ws}/files/parse", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> parse(Actor actor, @PathVariable long ws, @RequestParam("file") MultipartFile file) throws IOException {
        access.require(actor, ws, Perm.ISSUE);
        TabularParser.Table t = parser.parse(file.getOriginalFilename(), file.getBytes());
        return Map.of("headers", t.headers(), "rows", t.rows(), "total", t.rows().size());
    }
}
