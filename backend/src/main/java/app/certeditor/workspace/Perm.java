package app.certeditor.workspace;

/** What a workspace member may do. Owners grant these per role (Settings → Permissions); checked on the server. */
public enum Perm {
    VIEW("view this workspace"),
    EDIT("edit templates, brochures and library documents"),
    PUBLISH("publish templates and approve library documents"),
    ISSUE("issue certificates or manage recipients"),
    SHARE("share documents by link or e-mail"),
    REVOKE("revoke certificates and share links"),
    APPROVE("approve or reject batches before they are issued"),
    MANAGE("change workspace settings, members or API keys");

    public final String description;

    Perm(String description) { this.description = description; }
}
