package app.certeditor.auth;

import app.certeditor.common.Tokens;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Map;

/**
 * Resolves the caller for every /api request and sets security headers on every response.
 *
 * <ul>
 *   <li>Browser: the HttpOnly session cookie. State-changing requests must also carry the
 *       X-Requested-With header, which a cross-site form cannot send (CSRF protection).</li>
 *   <li>API: "Authorization: Bearer ce_…" with a workspace API key.</li>
 * </ul>
 * Whether a resource needs a caller, and which role, is decided by the controllers.
 */
@Component
@Order(1)
public class AuthFilter extends OncePerRequestFilter {
    public static final String COOKIE = "ce_session";
    public static final String ATTR = "ce.actor";
    public static final String CSRF_HEADER = "X-Requested-With";

    private final JdbcTemplate jdbc;

    public AuthFilter(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        res.setHeader("X-Content-Type-Options", "nosniff");
        res.setHeader("Referrer-Policy", "strict-origin-when-cross-origin");
        res.setHeader("X-Frame-Options", "SAMEORIGIN");
        res.setHeader("Permissions-Policy", "camera=(), microphone=(), geolocation=()");
        String path = req.getRequestURI();
        if (!path.startsWith("/api/")) {
            res.setHeader("Content-Security-Policy", "default-src 'self'; img-src 'self' data: blob:; style-src 'self' 'unsafe-inline'; "
                    + "font-src 'self' data:; frame-src 'self' blob:; object-src 'none'; base-uri 'self'; frame-ancestors 'self'");
            chain.doFilter(req, res);
            return;
        }
        res.setHeader("Cache-Control", "no-store");

        String auth = req.getHeader("Authorization");
        if (auth != null && auth.startsWith("Bearer ")) {
            Actor a = apiKey(auth.substring(7).trim());
            if (a == null) {
                write(res, 401, "invalid_api_key", "The API key is not valid or has been revoked.");
                return;
            }
            req.setAttribute(ATTR, a);
        } else {
            String token = cookie(req);
            Actor a = token == null ? null : session(token);
            if (a != null) {
                boolean safe = switch (req.getMethod()) { case "GET", "HEAD", "OPTIONS" -> true; default -> false; };
                String h = req.getHeader(CSRF_HEADER);
                if (!safe && (h == null || h.isBlank())) {
                    write(res, 403, "csrf", "Missing the X-Requested-With header.");
                    return;
                }
                req.setAttribute(ATTR, a);
            }
        }
        chain.doFilter(req, res);
    }

    private Actor session(String token) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT u.id, u.email, u.name, s.expires_at FROM sessions s "
                + "JOIN users u ON u.id = s.user_id WHERE s.token_hash = ?", Tokens.sha256(token));
        if (rows.isEmpty()) return null;
        Map<String, Object> r = rows.get(0);
        if (((Timestamp) r.get("expires_at")).before(app.certeditor.common.Times.now())) return null;
        return Actor.user(((Number) r.get("id")).longValue(), (String) r.get("email"), (String) r.get("name"));
    }

    private Actor apiKey(String key) {
        if (!key.startsWith("ce_")) return null;
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, workspace_id, role, name FROM api_keys "
                + "WHERE key_hash = ? AND revoked_at IS NULL", Tokens.sha256(key));
        if (rows.isEmpty()) return null;
        Map<String, Object> r = rows.get(0);
        long id = ((Number) r.get("id")).longValue();
        jdbc.update("UPDATE api_keys SET last_used_at = ? WHERE id = ?", app.certeditor.common.Times.now(), id);
        return Actor.apiKey(id, ((Number) r.get("workspace_id")).longValue(), (String) r.get("role"), (String) r.get("name"));
    }

    static String cookie(HttpServletRequest req) {
        if (req.getCookies() == null) return null;
        for (Cookie c : req.getCookies()) if (COOKIE.equals(c.getName()) && !c.getValue().isBlank()) return c.getValue();
        return null;
    }

    private static void write(HttpServletResponse res, int status, String code, String message) throws IOException {
        res.setStatus(status);
        res.setContentType("application/json");
        res.getWriter().write("{\"error\":\"" + code + "\",\"message\":\"" + message + "\"}");
    }
}
