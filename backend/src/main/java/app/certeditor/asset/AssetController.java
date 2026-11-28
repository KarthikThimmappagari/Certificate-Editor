package app.certeditor.asset;

import app.certeditor.auth.Actor;
import app.certeditor.common.ApiException;
import app.certeditor.common.Rows;
import app.certeditor.workspace.Perm;
import app.certeditor.workspace.Role;
import app.certeditor.workspace.WorkspaceAccess;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/w/{ws}/assets")
public class AssetController {
    private final AssetService assets;
    private final WorkspaceAccess access;

    public AssetController(AssetService assets, WorkspaceAccess access) {
        this.assets = assets;
        this.access = access;
    }

    @GetMapping
    public List<Map<String, Object>> list(Actor actor, @PathVariable long ws) {
        access.require(actor, ws, Perm.VIEW);
        return Rows.out(assets.library(ws));
    }

    /** kind=library (named image for templates: DESIGN or MANAGE) or kind=upload (image field value: ISSUE or DESIGN). */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> upload(Actor actor, @PathVariable long ws, @RequestParam("file") MultipartFile file,
                                      @RequestParam(value = "name", required = false) String name,
                                      @RequestParam(value = "kind", defaultValue = "library") String kind) throws IOException {
        boolean library = !"upload".equalsIgnoreCase(kind);
        Role role = access.require(actor, ws, Perm.VIEW);
        boolean allowed = library ? access.can(actor, ws, Perm.EDIT) || access.can(actor, ws, Perm.MANAGE) : access.can(actor, ws, Perm.ISSUE) || access.can(actor, ws, Perm.EDIT);
        if (!allowed) throw ApiException.forbidden("Your role is not allowed to upload images here.");
        return assets.upload(actor, ws, file.getBytes(), name, library);
    }

    @GetMapping("/{id}/content")
    public ResponseEntity<byte[]> content(Actor actor, @PathVariable long ws, @PathVariable long id) {
        access.require(actor, ws, Perm.VIEW);
        AssetService.Content c = assets.content(ws, id);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(c.contentType()))
                .cacheControl(CacheControl.noStore()).body(c.bytes());
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> delete(Actor actor, @PathVariable long ws, @PathVariable long id) {
        Role role = access.require(actor, ws, Perm.VIEW);
        if (!access.can(actor, ws, Perm.EDIT) && !access.can(actor, ws, Perm.MANAGE)) throw ApiException.forbidden("Your role is not allowed to delete images.");
        assets.delete(actor, ws, id);
        return Map.of("ok", true);
    }
}
