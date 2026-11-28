package app.certeditor.workspace;

import java.util.EnumSet;
import java.util.Set;

/**
 * OWNER: everything, including branding, members, settings, API keys and batch approval.
 * EDITOR: designs, previews and publishes templates.
 * ISSUER: manages recipients, issues, downloads and revokes certificates.
 * VIEWER: read-only (templates, history, downloads).
 */
public enum Role {
    OWNER(EnumSet.allOf(Perm.class)),
    EDITOR(EnumSet.of(Perm.VIEW, Perm.DESIGN)),
    ISSUER(EnumSet.of(Perm.VIEW, Perm.ISSUE, Perm.REVOKE)),
    VIEWER(EnumSet.of(Perm.VIEW));

    private final Set<Perm> perms;

    Role(Set<Perm> perms) { this.perms = perms; }

    public boolean can(Perm p) { return perms.contains(p); }

    public Set<Perm> perms() { return perms; }

    public static Role parse(String s) {
        try {
            return Role.valueOf(s == null ? "" : s.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw app.certeditor.common.ApiException.badRequest("Role must be one of OWNER, EDITOR, ISSUER, VIEWER.");
        }
    }
}
