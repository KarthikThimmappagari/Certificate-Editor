package app.certeditor.doc;

import app.certeditor.auth.Actor;
import app.certeditor.common.ApiException;
import app.certeditor.common.Audit;
import app.certeditor.common.Rows;
import app.certeditor.common.Times;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * "Online references" on a template/brochure or document: a web address, or a private library
 * document. A document reference is only a pointer: opening it goes through the normal
 * workspace check (or the recipient sees that it is internal), so linking never widens access.
 */
@Service
public class LinkService {
    public enum Owner { TEMPLATE, DOCUMENT }

    private static final Pattern URL = Pattern.compile("^https?://[^\\s<>\"]{1,990}$");

    private final JdbcTemplate jdbc;
    private final Audit audit;

    public LinkService(JdbcTemplate jdbc, Audit audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    public List<Map<String, Object>> list(long ws, Owner owner, long ownerId) {
        requireOwner(ws, owner, ownerId);
        return Rows.out(jdbc.queryForList("SELECT l.id, l.label, l.url, l.document_id, d.title AS document_title, d.status AS document_status "
                + "FROM item_links l LEFT JOIN documents d ON d.id = l.document_id AND d.workspace_id = l.workspace_id "
                + "WHERE l.workspace_id = ? AND l.owner_type = ? AND l.owner_id = ? ORDER BY l.id", ws, owner.name(), ownerId));
    }

    public Map<String, Object> add(Actor actor, long ws, Owner owner, long ownerId, String label, String url, Long documentId) {
        requireOwner(ws, owner, ownerId);
        String lbl = label == null ? "" : label.trim();
        if (lbl.isEmpty() || lbl.length() > 200) throw ApiException.invalid("Give the link a label (200 max).", Map.of("label", "required"));
        String u = url == null || url.isBlank() ? null : url.trim();
        if ((u == null) == (documentId == null)) throw ApiException.invalid("Link to either a web address or a library document.", Map.of("url", "one_of"));
        if (u != null && !URL.matcher(u).matches()) throw ApiException.invalid("Web addresses must start with http:// or https://.", Map.of("url", "invalid"));
        if (documentId != null) {
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM documents WHERE id = ? AND workspace_id = ?", Integer.class, documentId, ws);
            if (n == null || n == 0) throw ApiException.notFound("Document");
        }
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM item_links WHERE workspace_id = ? AND owner_type = ? AND owner_id = ?", Long.class, ws, owner.name(), ownerId);
        if (count != null && count >= 20) throw ApiException.invalid("Up to 20 links per item.", Map.of("links", "too_many"));
        jdbc.update("INSERT INTO item_links (workspace_id, owner_type, owner_id, label, url, document_id, created_by, created_at) VALUES (?,?,?,?,?,?,?,?)",
                ws, owner.name(), ownerId, lbl, u, documentId, actor.userId(), Times.now());
        audit.log(ws, actor, "link.add", owner.name().toLowerCase() + ":" + ownerId, lbl);
        return Map.of("links", list(ws, owner, ownerId));
    }

    public void remove(Actor actor, long ws, long linkId) {
        int n = jdbc.update("DELETE FROM item_links WHERE id = ? AND workspace_id = ?", linkId, ws);
        if (n == 0) throw ApiException.notFound("Link");
        audit.log(ws, actor, "link.remove", "link:" + linkId, null);
    }

    /**
     * References for a public recipient page: web addresses in full; library documents only as
     * "internal" with an in-app path that requires sign-in and workspace access.
     */
    public List<Map<String, Object>> forRecipient(long ws, Owner owner, long ownerId) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> l : jdbc.queryForList("SELECT label, url, document_id FROM item_links WHERE workspace_id = ? AND owner_type = ? "
                + "AND owner_id = ? ORDER BY id", ws, owner.name(), ownerId)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("label", l.get("label"));
            if (l.get("url") != null) m.put("url", l.get("url"));
            else {
                m.put("internal", true);
                m.put("appPath", "/w/" + ws + "/documents/" + l.get("document_id"));
            }
            out.add(m);
        }
        return out;
    }

    private void requireOwner(long ws, Owner owner, long id) {
        String table = owner == Owner.TEMPLATE ? "templates" : "documents";
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE id = ? AND workspace_id = ?", Integer.class, id, ws);
        if (n == null || n == 0) throw ApiException.notFound(owner == Owner.TEMPLATE ? "Template" : "Document");
    }
}
