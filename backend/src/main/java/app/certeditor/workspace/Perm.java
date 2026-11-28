package app.certeditor.workspace;

public enum Perm {
    VIEW("view this workspace"),
    DESIGN("edit or publish templates"),
    ISSUE("issue certificates or manage recipients"),
    REVOKE("revoke certificates"),
    APPROVE("approve or reject batches before they are issued"),
    MANAGE("change workspace settings, members or API keys");

    public final String description;

    Perm(String description) { this.description = description; }
}
