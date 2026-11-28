package app.certeditor.common;

import app.certeditor.auth.Actor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Append-only record of security-relevant actions (publish, issue, revoke, membership changes). */
@Component
public class Audit {
    private final JdbcTemplate jdbc;

    public Audit(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public void log(Long workspaceId, Actor actor, String action, String target, String detail) {
        jdbc.update("INSERT INTO audit_log (workspace_id, actor, action, target, detail) VALUES (?,?,?,?,?)",
                workspaceId, actor == null ? null : actor.label(), action, target,
                detail == null ? null : detail.substring(0, Math.min(1000, detail.length())));
    }
}
