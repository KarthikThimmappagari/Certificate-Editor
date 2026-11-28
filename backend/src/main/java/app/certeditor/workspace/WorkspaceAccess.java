package app.certeditor.workspace;

import app.certeditor.auth.Actor;
import app.certeditor.common.ApiException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * The single server-side gate for workspace data. Every workspace endpoint calls require() first;
 * every query after it filters on the same workspace id. A workspace the caller does not belong to
 * answers 404, so its existence is not revealed.
 */
@Component
public class WorkspaceAccess {
    private final JdbcTemplate jdbc;

    public WorkspaceAccess(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public Role require(Actor actor, long workspaceId, Perm perm) {
        Role role = roleOf(actor, workspaceId);
        if (role == null) throw ApiException.notFound("Workspace");
        if (!role.can(perm)) {
            throw ApiException.forbidden("Your role (" + role.name().toLowerCase() + ") is not allowed to " + perm.description + ".");
        }
        return role;
    }

    public Role roleOf(Actor actor, long workspaceId) {
        if (actor.isApiKey()) {
            return actor.apiKeyWorkspaceId() == workspaceId ? Role.valueOf(actor.apiKeyRole()) : null;
        }
        List<String> r = jdbc.queryForList("SELECT role FROM memberships WHERE workspace_id = ? AND user_id = ?",
                String.class, workspaceId, actor.userId());
        return r.isEmpty() ? null : Role.valueOf(r.get(0));
    }
}
