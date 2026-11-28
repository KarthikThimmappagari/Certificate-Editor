package app.certeditor.asset;

import app.certeditor.auth.Actor;
import app.certeditor.common.ApiException;
import app.certeditor.common.Audit;
import app.certeditor.common.Times;
import app.certeditor.storage.FileStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;

import java.sql.PreparedStatement;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Images: the library (named, used by templates as {{img:name}}, logos, signatures, backgrounds)
 * and one-off uploads that are the value of an image field ("asset:123").
 * Only PNG, JPEG and GIF are accepted (checked by content, not by the file name): those are what
 * the PDF renderer can draw, and none of them can carry script.
 */
@Service
public class AssetService {
    public static final Pattern NAME = Pattern.compile("^[A-Za-z0-9_-]{1,60}$");
    public static final Pattern REF = Pattern.compile("^asset:(\\d{1,18})$");
    private static final int MAX_BYTES = 3 * 1024 * 1024;

    public record Content(byte[] bytes, String contentType) { }

    private final JdbcTemplate jdbc;
    private final FileStore store;
    private final Audit audit;

    public AssetService(JdbcTemplate jdbc, FileStore store, Audit audit) {
        this.jdbc = jdbc;
        this.store = store;
        this.audit = audit;
    }

    public static String sniff(byte[] b) {
        if (b.length > 8 && (b[0] & 0xff) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return "image/png";
        if (b.length > 3 && (b[0] & 0xff) == 0xFF && (b[1] & 0xff) == 0xD8 && (b[2] & 0xff) == 0xFF) return "image/jpeg";
        if (b.length > 6 && b[0] == 'G' && b[1] == 'I' && b[2] == 'F' && b[3] == '8') return "image/gif";
        return null;
    }

    public Map<String, Object> upload(Actor actor, long workspaceId, byte[] bytes, String name, boolean library) {
        if (bytes == null || bytes.length == 0) throw ApiException.badRequest("Choose an image file.");
        if (bytes.length > MAX_BYTES) throw ApiException.invalid("Images must be 3 MB or smaller.", Map.of("file", "too_large"));
        String type = sniff(bytes);
        if (type == null) throw ApiException.invalid("Use a PNG, JPEG or GIF image.", Map.of("file", "unsupported_type"));
        String n = name == null ? "" : name.trim();
        if (library) {
            if (!NAME.matcher(n).matches()) {
                throw ApiException.invalid("Image names may use letters, digits, - and _ (up to 60), e.g. principal_signature.", Map.of("name", "invalid"));
            }
            Integer taken = jdbc.queryForObject("SELECT COUNT(*) FROM assets WHERE workspace_id = ? AND kind = 'LIBRARY' AND deleted_at IS NULL "
                    + "AND LOWER(name) = LOWER(?)", Integer.class, workspaceId, n);
            if (taken != null && taken > 0) throw ApiException.conflict("An image named '" + n + "' already exists. Delete it first or pick another name.");
        } else {
            n = "upload";
        }
        String key = "ws/" + workspaceId + "/images/" + UUID.randomUUID() + (type.equals("image/png") ? ".png" : type.equals("image/gif") ? ".gif" : ".jpg");
        store.put(key, bytes, type);
        final String fname = n;
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(c -> {
            PreparedStatement ps = c.prepareStatement("INSERT INTO assets (workspace_id, name, kind, content_type, size_bytes, storage_key, created_by, created_at) "
                    + "VALUES (?,?,?,?,?,?,?,?)", new String[]{"id"});
            ps.setLong(1, workspaceId);
            ps.setString(2, fname);
            ps.setString(3, library ? "LIBRARY" : "UPLOAD");
            ps.setString(4, type);
            ps.setLong(5, bytes.length);
            ps.setString(6, key);
            if (actor.userId() == null) ps.setNull(7, java.sql.Types.BIGINT); else ps.setLong(7, actor.userId());
            ps.setTimestamp(8, Times.now());
            return ps;
        }, keys);
        long id = keys.getKey().longValue();
        if (library) audit.log(workspaceId, actor, "asset.upload", "asset:" + id, fname);
        return Map.of("id", id, "name", fname, "ref", "asset:" + id, "contentType", type, "sizeBytes", bytes.length);
    }

    public List<Map<String, Object>> library(long workspaceId) {
        return jdbc.queryForList("SELECT id, name, content_type, size_bytes, created_at FROM assets WHERE workspace_id = ? "
                + "AND kind = 'LIBRARY' AND deleted_at IS NULL ORDER BY name", workspaceId);
    }

    public Content content(long workspaceId, long id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT storage_key, content_type FROM assets WHERE id = ? AND workspace_id = ? "
                + "AND deleted_at IS NULL", id, workspaceId);
        if (rows.isEmpty()) throw ApiException.notFound("Image");
        return new Content(store.get((String) rows.get(0).get("storage_key")), (String) rows.get(0).get("content_type"));
    }

    public boolean exists(long workspaceId, long id) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM assets WHERE id = ? AND workspace_id = ? AND deleted_at IS NULL",
                Integer.class, id, workspaceId);
        return n != null && n > 0;
    }

    public Long idByName(long workspaceId, String name) {
        List<Long> ids = jdbc.queryForList("SELECT id FROM assets WHERE workspace_id = ? AND kind = 'LIBRARY' AND deleted_at IS NULL "
                + "AND LOWER(name) = LOWER(?) ORDER BY id DESC", Long.class, workspaceId, name);
        return ids.isEmpty() ? null : ids.get(0);
    }

    public void delete(Actor actor, long workspaceId, long id) {
        int n = jdbc.update("UPDATE assets SET deleted_at = ? WHERE id = ? AND workspace_id = ? AND kind = 'LIBRARY' AND deleted_at IS NULL",
                Times.now(), id, workspaceId);
        if (n == 0) throw ApiException.notFound("Image");
        audit.log(workspaceId, actor, "asset.delete", "asset:" + id, null);
    }

    public String dataUri(long workspaceId, long id) {
        try {
            Content c = content(workspaceId, id);
            return "data:" + c.contentType() + ";base64," + Base64.getEncoder().encodeToString(c.bytes());
        } catch (ApiException e) {
            return "";
        }
    }
}
