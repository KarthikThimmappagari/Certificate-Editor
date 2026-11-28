package app.certeditor.workspace;

import app.certeditor.asset.AssetService;
import app.certeditor.auth.Actor;
import app.certeditor.common.ApiException;
import app.certeditor.common.Rows;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
public class WorkspaceController {
    private final WorkspaceService workspaces;
    private final WorkspaceAccess access;
    private final AssetService assets;

    public WorkspaceController(WorkspaceService workspaces, WorkspaceAccess access, AssetService assets) {
        this.workspaces = workspaces;
        this.access = access;
        this.assets = assets;
    }

    public record CreateRequest(String name) { }
    public record InviteRequest(String email, String role) { }
    public record RoleRequest(String role) { }
    public record ApiKeyRequest(String name, String role) { }

    @PostMapping("/api/workspaces")
    public Map<String, Object> create(Actor actor, @RequestBody CreateRequest r) {
        return workspaces.create(actor, r.name());
    }

    @GetMapping("/api/w/{ws}")
    public Map<String, Object> get(Actor actor, @PathVariable long ws) {
        Role role = access.require(actor, ws, Perm.VIEW);
        Map<String, Object> out = new LinkedHashMap<>(workspaces.settings(ws));
        out.put("id", ws);
        out.put("role", role.name());
        out.put("permissions", workspaces.permissionsOf(ws, role));
        return out;
    }

    @PutMapping("/api/w/{ws}/settings")
    public Map<String, Object> settings(Actor actor, @PathVariable long ws, @RequestBody Map<String, Object> body) {
        access.require(actor, ws, Perm.MANAGE);
        return workspaces.updateSettings(actor, ws, body);
    }

    @PostMapping(value = "/api/w/{ws}/settings/logo", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> logo(Actor actor, @PathVariable long ws, @RequestParam("file") MultipartFile file) throws IOException {
        access.require(actor, ws, Perm.MANAGE);
        Map<String, Object> a = assets.upload(actor, ws, file.getBytes(), null, false);
        workspaces.setLogo(actor, ws, ((Number) a.get("id")).longValue());
        return workspaces.settings(ws);
    }

    @DeleteMapping("/api/w/{ws}/settings/logo")
    public Map<String, Object> removeLogo(Actor actor, @PathVariable long ws) {
        access.require(actor, ws, Perm.MANAGE);
        workspaces.setLogo(actor, ws, null);
        return workspaces.settings(ws);
    }

    @GetMapping("/api/w/{ws}/members")
    public Map<String, Object> members(Actor actor, @PathVariable long ws) {
        Role role = access.require(actor, ws, Perm.VIEW);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("members", Rows.out(workspaces.members(ws)));
        if (access.can(actor, ws, Perm.MANAGE)) out.put("invitations", Rows.out(workspaces.pendingInvitations(ws)));
        return out;
    }

    @PostMapping("/api/w/{ws}/invitations")
    public Map<String, Object> invite(Actor actor, @PathVariable long ws, @RequestBody InviteRequest r) {
        access.require(actor, ws, Perm.MANAGE);
        if (actor.isApiKey()) throw ApiException.forbidden("Invitations are sent by people, not API keys.");
        return workspaces.invite(actor, ws, r.email(), Role.parse(r.role()));
    }

    @DeleteMapping("/api/w/{ws}/invitations/{id}")
    public Map<String, Object> revokeInvite(Actor actor, @PathVariable long ws, @PathVariable long id) {
        access.require(actor, ws, Perm.MANAGE);
        workspaces.revokeInvitation(actor, ws, id);
        return Map.of("ok", true);
    }

    @PutMapping("/api/w/{ws}/members/{userId}")
    public Map<String, Object> changeRole(Actor actor, @PathVariable long ws, @PathVariable long userId, @RequestBody RoleRequest r) {
        access.require(actor, ws, Perm.MANAGE);
        workspaces.changeRole(actor, ws, userId, Role.parse(r.role()));
        return Map.of("ok", true);
    }

    @DeleteMapping("/api/w/{ws}/members/{userId}")
    public Map<String, Object> remove(Actor actor, @PathVariable long ws, @PathVariable long userId) {
        if (!actor.isApiKey() && actor.userId() == userId) access.require(actor, ws, Perm.VIEW); // anyone may leave
        else access.require(actor, ws, Perm.MANAGE);
        workspaces.removeMember(actor, ws, userId);
        return Map.of("ok", true);
    }

    @GetMapping("/api/w/{ws}/api-keys")
    public List<Map<String, Object>> apiKeys(Actor actor, @PathVariable long ws) {
        access.require(actor, ws, Perm.MANAGE);
        return Rows.out(workspaces.apiKeys(ws));
    }

    @PostMapping("/api/w/{ws}/api-keys")
    public Map<String, Object> createKey(Actor actor, @PathVariable long ws, @RequestBody ApiKeyRequest r) {
        access.require(actor, ws, Perm.MANAGE);
        if (actor.isApiKey()) throw ApiException.forbidden("API keys cannot create other API keys.");
        return workspaces.createApiKey(actor, ws, r.name(), Role.parse(r.role()));
    }

    @DeleteMapping("/api/w/{ws}/api-keys/{id}")
    public Map<String, Object> revokeKey(Actor actor, @PathVariable long ws, @PathVariable long id) {
        access.require(actor, ws, Perm.MANAGE);
        workspaces.revokeApiKey(actor, ws, id);
        return Map.of("ok", true);
    }

    @GetMapping("/api/w/{ws}/audit")
    public List<Map<String, Object>> audit(Actor actor, @PathVariable long ws) {
        access.require(actor, ws, Perm.MANAGE);
        return Rows.out(workspaces.auditLog(ws));
    }

    @GetMapping("/api/w/{ws}/audit/export.csv")
    public void auditExport(Actor actor, @PathVariable long ws, jakarta.servlet.http.HttpServletResponse res) throws IOException {
        access.require(actor, ws, Perm.MANAGE);
        res.setContentType("text/csv;charset=UTF-8");
        res.setHeader("Content-Disposition", "attachment; filename=\"activity.csv\"");
        java.io.Writer w = new java.io.OutputStreamWriter(res.getOutputStream(), java.nio.charset.StandardCharsets.UTF_8);
        w.write('\uFEFF');
        app.certeditor.common.Csv.row(w, List.of("time", "actor", "action", "target", "detail"));
        for (Map<String, Object> a : workspaces.auditLog(ws, 50000)) {
            app.certeditor.common.Csv.row(w, java.util.Arrays.asList(app.certeditor.common.Times.iso((java.sql.Timestamp) a.get("created_at")),
                    a.get("actor"), a.get("action"), a.get("target"), a.get("detail")));
        }
        w.flush();
    }

    // Invitations are opened from an e-mailed link: describing one needs no sign-in, accepting does.
    @GetMapping("/api/invitations/{token}")
    public Map<String, Object> describeInvitation(@PathVariable String token) {
        return workspaces.describeInvitation(token);
    }

    @PostMapping("/api/invitations/{token}/accept")
    public Map<String, Object> accept(Actor actor, @PathVariable String token) {
        return workspaces.acceptInvitation(token, actor);
    }
}
