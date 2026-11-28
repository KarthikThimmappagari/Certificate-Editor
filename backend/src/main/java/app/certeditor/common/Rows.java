package app.certeditor.common;

import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Database rows as API objects: camelCase keys and ISO-8601 UTC timestamps. */
public final class Rows {
    private Rows() { }

    public static List<Map<String, Object>> out(List<Map<String, Object>> rows) {
        return rows.stream().map(Rows::out).toList();
    }

    public static Map<String, Object> out(Map<String, Object> row) {
        Map<String, Object> m = new LinkedHashMap<>();
        row.forEach((k, v) -> m.put(camel(k), v instanceof Timestamp t ? Times.iso(t) : v instanceof java.sql.Date d ? d.toString() : v));
        return m;
    }

    static String camel(String key) {
        String k = key.toLowerCase();
        StringBuilder sb = new StringBuilder(k.length());
        boolean up = false;
        for (char c : k.toCharArray()) {
            if (c == '_') { up = true; continue; }
            sb.append(up ? Character.toUpperCase(c) : c);
            up = false;
        }
        return sb.toString();
    }
}
