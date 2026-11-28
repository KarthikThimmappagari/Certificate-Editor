package app.certeditor.workspace;

import java.util.EnumSet;
import java.util.Set;

/**
 * Default permissions per role. Owners can change what EDITOR, ISSUER and VIEWER may do per
 * workspace (stored in settings.permissions); OWNER always has everything and MANAGE stays
 * owner-only. {@link WorkspaceAccess} applies the workspace's matrix.
 *
 * OWNER: everything, including branding, members, settings, API keys and batch approval.
 * EDITOR: designs, publishes templates and brochures; manages the library; shares documents.
 * ISSUER: manages recipients, issues, shares, downloads and revokes certificates.
 * VIEWER: read-only (templates, library, history, downloads).
 */
public enum Role {
    OWNER(EnumSet.allOf(Perm.class)),
    EDITOR(EnumSet.of(Perm.VIEW, Perm.EDIT, Perm.PUBLISH, Perm.SHARE)),
    ISSUER(EnumSet.of(Perm.VIEW, Perm.ISSUE, Perm.SHARE, Perm.REVOKE)),
    VIEWER(EnumSet.of(Perm.VIEW));

    private final Set<Perm> perms;

    Role(Set<Perm> perms) { this.perms = perms; }

    /** The default (built-in) permissions; use WorkspaceAccess for a workspace's effective ones. */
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
