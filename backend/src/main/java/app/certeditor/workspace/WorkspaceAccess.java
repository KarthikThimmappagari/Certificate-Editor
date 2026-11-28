package app.certeditor.workspace;

import app.certeditor.auth.Actor;
import app.certeditor.common.ApiException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/**
 * The single server-side gate for workspace data. Every workspace endpoint calls require() first;
 * every query after it filters on the same workspace id. A workspace the caller does not belong to
 * answers 404, so its existence is not revealed. Permissions come from the workspace's role
 * matrix (owners can adjust it), falling back to the built-in defaults.
 */
@Component
public class WorkspaceAccess {
    private final JdbcTemplate jdbc;
    private final WorkspaceService workspaces;

    public WorkspaceAccess(JdbcTemplate jdbc, WorkspaceService workspaces) {
        this.jdbc = jdbc;
        this.workspaces = workspaces;
    }

    public Role require(Actor actor, long workspaceId, Perm perm) {
        Role role = roleOf(actor, workspaceId);
        if (role == null) throw ApiException.notFound("Workspace");
        if (!workspaces.permissionsOf(workspaceId, role).contains(perm)) {
            throw ApiException.forbidden("Your role (" + role.name().toLowerCase() + ") is not allowed to " + perm.description + ".");
        }
        return role;
    }

    /** True when the caller is a member with this permission (no exception). */
    public boolean can(Actor actor, long workspaceId, Perm perm) {
        Role role = roleOf(actor, workspaceId);
        return role != null && workspaces.permissionsOf(workspaceId, role).contains(perm);
    }

    public Set<Perm> permissions(Actor actor, long workspaceId) {
        Role role = roleOf(actor, workspaceId);
        return role == null ? Set.of() : workspaces.permissionsOf(workspaceId, role);
    }

    public Role roleOf(Actor actor, long workspaceId) {
        if (actor == null) return null;
        if (actor.isApiKey()) {
            return actor.apiKeyWorkspaceId() == workspaceId ? Role.valueOf(actor.apiKeyRole()) : null;
        }
        List<String> r = jdbc.queryForList("SELECT role FROM memberships WHERE workspace_id = ? AND user_id = ?",
                String.class, workspaceId, actor.userId());
        return r.isEmpty() ? null : Role.valueOf(r.get(0));
    }
}
