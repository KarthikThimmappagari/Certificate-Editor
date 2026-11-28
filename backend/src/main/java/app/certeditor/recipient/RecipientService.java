package app.certeditor.recipient;

import app.certeditor.auth.Actor;
import app.certeditor.auth.AuthService;
import app.certeditor.common.ApiException;
import app.certeditor.common.Audit;
import app.certeditor.common.Json;
import app.certeditor.common.Rows;
import app.certeditor.common.Times;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Saved recipients: people certificates are issued to again and again. Kept apart from template
 * test data, which never leaves the editor. Each has a name, optional e-mail and external reference
 * (e.g. a student or employee ID from another system) and free-form data that pre-fills template
 * fields with the same key.
 */
@Service
public class RecipientService {
    public record Input(String name, String email, String externalRef, Map<String, Object> data) { }

    private final JdbcTemplate jdbc;
    private final Audit audit;

    public RecipientService(JdbcTemplate jdbc, Audit audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    public Map<String, Object> search(long ws, String q, int page, int size) {
        int limit = Math.max(1, Math.min(size, 200));
        int offset = Math.max(0, page) * limit;
        String like = "%" + (q == null ? "" : q.trim().toLowerCase(Locale.ROOT)) + "%";
        String where = " FROM recipients WHERE workspace_id = ? AND (LOWER(name) LIKE ? OR LOWER(COALESCE(email,'')) LIKE ? OR LOWER(COALESCE(external_ref,'')) LIKE ?)";
        Integer total = jdbc.queryForObject("SELECT COUNT(*)" + where, Integer.class, ws, like, like, like);
        List<Map<String, Object>> rows = Rows.out(jdbc.queryForList("SELECT id, name, email, external_ref, data, updated_at" + where
                + " ORDER BY name LIMIT " + limit + " OFFSET " + offset, ws, like, like, like));
        rows.forEach(r -> r.put("data", Json.map((String) r.get("data"))));
        return Map.of("items", rows, "total", total == null ? 0 : total);
    }

    public Map<String, Object> get(long ws, long id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, name, email, external_ref, data, updated_at FROM recipients WHERE id = ? AND workspace_id = ?", id, ws);
        if (rows.isEmpty()) throw ApiException.notFound("Recipient");
        Map<String, Object> r = Rows.out(rows.get(0));
        r.put("data", Json.map((String) r.get("data")));
        return r;
    }

    /** Field errors for one recipient, or empty when it is valid. Normalises the input in place. */
    static Map<String, String> check(Input in, Map<String, Object> normalized) {
        Map<String, String> errors = new LinkedHashMap<>();
        String name = in.name() == null ? "" : in.name().trim();
        if (name.isEmpty()) errors.put("name", "Name is required.");
        else if (name.length() > 200) errors.put("name", "Name is too long (200 max).");
        String email = in.email() == null ? "" : in.email().trim().toLowerCase(Locale.ROOT);
        if (!email.isEmpty() && !AuthService.EMAIL.matcher(email).matches()) errors.put("email", "'" + in.email() + "' is not a valid e-mail address.");
        String ref = in.externalRef() == null ? "" : in.externalRef().trim();
        if (ref.length() > 100) errors.put("externalRef", "Reference is too long (100 max).");
        Map<String, Object> data = new LinkedHashMap<>();
        if (in.data() != null) {
            for (Map.Entry<String, Object> e : in.data().entrySet()) {
                if (e.getKey() == null || !e.getKey().matches("^[A-Za-z][A-Za-z0-9_]{0,39}$")) {
                    errors.put("data", "Data key '" + e.getKey() + "' must start with a letter and use letters, digits and _.");
                    continue;
                }
                String v = e.getValue() == null ? "" : e.getValue().toString().trim();
                if (v.length() > 2000) errors.put("data." + e.getKey(), "Value of '" + e.getKey() + "' is too long.");
                data.put(e.getKey(), v);
            }
            if (data.size() > 100) errors.put("data", "Up to 100 data fields per recipient.");
        }
        normalized.put("name", name);
        normalized.put("email", email.isEmpty() ? null : email);
        normalized.put("externalRef", ref.isEmpty() ? null : ref);
        normalized.put("data", data);
        return errors;
    }

    public Map<String, Object> create(Actor actor, long ws, Input in) {
        Map<String, Object> n = new LinkedHashMap<>();
        Map<String, String> errors = check(in, n);
        if (!errors.isEmpty()) throw ApiException.invalid("Some details need attention.", errors);
        return get(ws, insert(ws, n));
    }

    public Map<String, Object> update(Actor actor, long ws, long id, Input in) {
        get(ws, id);
        Map<String, Object> n = new LinkedHashMap<>();
        Map<String, String> errors = check(in, n);
        if (!errors.isEmpty()) throw ApiException.invalid("Some details need attention.", errors);
        jdbc.update("UPDATE recipients SET name = ?, email = ?, external_ref = ?, data = ?, updated_at = ? WHERE id = ? AND workspace_id = ?",
                n.get("name"), n.get("email"), n.get("externalRef"), Json.write(n.get("data")), Times.now(), id, ws);
        return get(ws, id);
    }

    public void delete(Actor actor, long ws, long id) {
        if (jdbc.update("DELETE FROM recipients WHERE id = ? AND workspace_id = ?", id, ws) == 0) throw ApiException.notFound("Recipient");
        audit.log(ws, actor, "recipient.delete", "recipient:" + id, null);
    }

    private long insert(long ws, Map<String, Object> n) {
        org.springframework.jdbc.support.GeneratedKeyHolder keys = new org.springframework.jdbc.support.GeneratedKeyHolder();
        jdbc.update(c -> {
            var ps = c.prepareStatement("INSERT INTO recipients (workspace_id, name, email, external_ref, data, created_at, updated_at) VALUES (?,?,?,?,?,?,?)",
                    new String[]{"id"});
            ps.setLong(1, ws);
            ps.setString(2, (String) n.get("name"));
            ps.setString(3, (String) n.get("email"));
            ps.setString(4, (String) n.get("externalRef"));
            ps.setString(5, Json.write(n.get("data")));
            ps.setTimestamp(6, Times.now());
            ps.setTimestamp(7, Times.now());
            return ps;
        }, keys);
        return keys.getKey().longValue();
    }

    /**
     * Imports many recipients. Every row is validated first; if any row is invalid nothing is saved
     * and the errors are returned per row (1-based, as in the file). A row whose external reference
     * (or, without one, e-mail) matches an existing recipient updates it.
     */
    @Transactional
    public Map<String, Object> importRows(Actor actor, long ws, List<Input> rows) {
        if (rows == null || rows.isEmpty()) throw ApiException.badRequest("There are no rows to import.");
        if (rows.size() > TabularParser.MAX_ROWS) throw ApiException.invalid("Import up to " + TabularParser.MAX_ROWS + " rows at a time.", null);
        List<Map<String, Object>> normalized = new ArrayList<>();
        List<Map<String, Object>> rowErrors = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            Map<String, Object> n = new LinkedHashMap<>();
            Map<String, String> e = check(rows.get(i), n);
            if (!e.isEmpty()) rowErrors.add(Map.of("row", i + 1, "errors", e));
            normalized.add(n);
        }
        if (!rowErrors.isEmpty()) throw ApiException.invalid(rowErrors.size() + " row(s) need attention. Nothing was imported.", Map.of("rows", rowErrors));
        int created = 0, updated = 0;
        for (Map<String, Object> n : normalized) {
            Long existing = null;
            if (n.get("externalRef") != null) {
                existing = jdbc.queryForList("SELECT id FROM recipients WHERE workspace_id = ? AND external_ref = ?", Long.class, ws, n.get("externalRef"))
                        .stream().findFirst().orElse(null);
            } else if (n.get("email") != null) {
                existing = jdbc.queryForList("SELECT id FROM recipients WHERE workspace_id = ? AND email = ? AND external_ref IS NULL", Long.class, ws, n.get("email"))
                        .stream().findFirst().orElse(null);
            }
            if (existing != null) {
                jdbc.update("UPDATE recipients SET name = ?, email = ?, data = ?, updated_at = ? WHERE id = ?", n.get("name"), n.get("email"),
                        Json.write(n.get("data")), Times.now(), existing);
                updated++;
            } else {
                insert(ws, n);
                created++;
            }
        }
        audit.log(ws, actor, "recipient.import", null, created + " created, " + updated + " updated");
        return Map.of("created", created, "updated", updated);
    }
}
