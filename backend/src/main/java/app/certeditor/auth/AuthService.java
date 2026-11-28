package app.certeditor.auth;

import app.certeditor.common.ApiException;
import app.certeditor.common.Times;
import app.certeditor.common.Tokens;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.PreparedStatement;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

@Service
public class AuthService {
    public static final Pattern EMAIL = Pattern.compile("^[^\\s@]{1,64}@[^\\s@]{1,190}\\.[^\\s@]{2,}$");
    private static final long RESET_TTL_SECONDS = 3600;

    private final JdbcTemplate jdbc;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(11);
    private final Mailer mailer;
    private final String publicUrl;
    private final int sessionDays;
    private final boolean allowSignup;
    /** Compared against when the e-mail is unknown, so sign-in takes the same time either way. */
    private final String dummyHash;

    public AuthService(JdbcTemplate jdbc, Mailer mailer, @Value("${app.public-url}") String publicUrl,
                       @Value("${app.session-days}") int sessionDays, @Value("${app.allow-signup}") boolean allowSignup) {
        this.jdbc = jdbc;
        this.mailer = mailer;
        this.publicUrl = publicUrl.replaceAll("/+$", "");
        this.sessionDays = sessionDays;
        this.allowSignup = allowSignup;
        this.dummyHash = encoder.encode("not-a-real-password");
    }

    public static String normalizeEmail(String email) {
        String e = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
        if (!EMAIL.matcher(e).matches()) throw ApiException.invalid("Enter a valid e-mail address.", Map.of("email", "invalid"));
        return e;
    }

    static void checkPassword(String password) {
        if (password == null || password.length() < 8) {
            throw ApiException.invalid("Use a password of at least 8 characters.", Map.of("password", "too_short"));
        }
        if (password.length() > 200) throw ApiException.invalid("That password is too long.", Map.of("password", "too_long"));
    }

    public boolean signupAllowed() { return allowSignup; }

    @Transactional
    public long signup(String name, String email, String password, boolean invited) {
        if (!allowSignup && !invited) throw ApiException.forbidden("Sign-up is by invitation only on this site.");
        String e = normalizeEmail(email);
        checkPassword(password);
        String n = name == null ? "" : name.trim();
        if (n.isEmpty() || n.length() > 120) throw ApiException.invalid("Enter your name.", Map.of("name", "required"));
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        try {
            jdbc.update(c -> {
                PreparedStatement ps = c.prepareStatement("INSERT INTO users (email, name, password_hash, created_at) VALUES (?,?,?,?)",
                        new String[]{"id"});
                ps.setString(1, e);
                ps.setString(2, n);
                ps.setString(3, encoder.encode(password));
                ps.setTimestamp(4, Times.now());
                return ps;
            }, keys);
        } catch (DuplicateKeyException dup) {
            throw ApiException.conflict("An account with this e-mail already exists. Sign in instead, or reset your password.");
        }
        return keys.getKey().longValue();
    }

    /** Returns the user id when the credentials are right. */
    public long authenticate(String email, String password) {
        String e = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, password_hash FROM users WHERE email = ?", e);
        String hash = rows.isEmpty() ? dummyHash : (String) rows.get(0).get("password_hash");
        boolean ok = encoder.matches(password == null ? "" : password, hash);
        if (rows.isEmpty() || !ok) throw new ApiException(401, "invalid_credentials", "The e-mail or password is not correct.");
        return ((Number) rows.get(0).get("id")).longValue();
    }

    public String createSession(long userId) {
        String token = Tokens.secret();
        jdbc.update("INSERT INTO sessions (token_hash, user_id, created_at, expires_at) VALUES (?,?,?,?)",
                Tokens.sha256(token), userId, Times.now(), Times.plusSeconds(sessionDays * 86400L));
        jdbc.update("DELETE FROM sessions WHERE expires_at < ?", Times.now());
        return token;
    }

    public void endSession(String token) {
        if (token != null) jdbc.update("DELETE FROM sessions WHERE token_hash = ?", Tokens.sha256(token));
    }

    public long sessionSeconds() { return sessionDays * 86400L; }

    /** Always succeeds from the caller's point of view, so it cannot be used to find out who has an account. */
    public void requestReset(String email) {
        String e = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
        List<Long> ids = jdbc.queryForList("SELECT id FROM users WHERE email = ?", Long.class, e);
        if (ids.isEmpty()) return;
        String token = Tokens.secret();
        jdbc.update("INSERT INTO password_resets (user_id, token_hash, created_at, expires_at) VALUES (?,?,?,?)",
                ids.get(0), Tokens.sha256(token), Times.now(), Times.plusSeconds(RESET_TTL_SECONDS));
        mailer.send(e, "Reset your Certificate Editor password",
                "Someone asked to reset the password for this account.\n\nChoose a new password here (the link works for one hour):\n"
                        + publicUrl + "/reset-password?token=" + token + "\n\nIf this wasn't you, ignore this e-mail.");
    }

    /** Sets the new password, signs out every other session, and returns the user id. */
    @Transactional
    public long resetPassword(String token, String password) {
        checkPassword(password);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, user_id, expires_at, used_at FROM password_resets WHERE token_hash = ?",
                Tokens.sha256(token == null ? "" : token));
        if (rows.isEmpty() || rows.get(0).get("used_at") != null
                || ((java.sql.Timestamp) rows.get(0).get("expires_at")).before(Times.now())) {
            throw new ApiException(400, "invalid_token", "This reset link is invalid or has expired. Please request a new one.");
        }
        long userId = ((Number) rows.get(0).get("user_id")).longValue();
        jdbc.update("UPDATE password_resets SET used_at = ? WHERE id = ?", Times.now(), rows.get(0).get("id"));
        jdbc.update("UPDATE users SET password_hash = ? WHERE id = ?", encoder.encode(password), userId);
        jdbc.update("DELETE FROM sessions WHERE user_id = ?", userId);
        return userId;
    }

    public Map<String, Object> user(long id) {
        return jdbc.queryForMap("SELECT id, email, name FROM users WHERE id = ?", id);
    }

}
