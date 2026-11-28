package app.certeditor.auth;

import app.certeditor.workspace.WorkspaceService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AuthService auth;
    private final WorkspaceService workspaces;
    private final RateLimiter limiter;
    private final Mailer mailer;
    private final boolean secureCookie;

    public AuthController(AuthService auth, WorkspaceService workspaces, RateLimiter limiter, Mailer mailer,
                          @Value("${app.cookie-secure}") boolean secureCookie) {
        this.auth = auth;
        this.workspaces = workspaces;
        this.limiter = limiter;
        this.mailer = mailer;
        this.secureCookie = secureCookie;
    }

    public record SignupRequest(String name, String email, String password, String inviteToken) { }
    public record LoginRequest(String email, String password) { }
    public record EmailRequest(String email) { }
    public record ResetRequest(String token, String password) { }

    @GetMapping("/config")
    public Map<String, Object> config() {
        return Map.of("signupAllowed", auth.signupAllowed(), "emailConfigured", mailer.configured());
    }

    @PostMapping("/signup")
    public Map<String, Object> signup(@RequestBody SignupRequest r, HttpServletRequest req, HttpServletResponse res) {
        limiter.check("signup:" + req.getRemoteAddr(), 20, 3600);
        boolean invited = r.inviteToken() != null && !r.inviteToken().isBlank();
        if (invited) workspaces.checkInvitationFor(r.inviteToken(), r.email());
        long id = auth.signup(r.name(), r.email(), r.password(), invited);
        if (invited) workspaces.acceptInvitation(r.inviteToken(), Actor.user(id, AuthService.normalizeEmail(r.email()), r.name()));
        startSession(id, res);
        return me(id);
    }

    @PostMapping("/login")
    public Map<String, Object> login(@RequestBody LoginRequest r, HttpServletRequest req, HttpServletResponse res) {
        limiter.check("login:" + req.getRemoteAddr(), 30, 900);
        limiter.check("login:" + String.valueOf(r.email()).toLowerCase(), 10, 900);
        long id = auth.authenticate(r.email(), r.password());
        startSession(id, res);
        return me(id);
    }

    @PostMapping("/logout")
    public Map<String, Object> logout(HttpServletRequest req, HttpServletResponse res) {
        auth.endSession(AuthFilter.cookie(req));
        res.addHeader(HttpHeaders.SET_COOKIE, cookie("", 0).toString());
        return Map.of("ok", true);
    }

    @PostMapping("/forgot-password")
    public Map<String, Object> forgot(@RequestBody EmailRequest r, HttpServletRequest req) {
        limiter.check("forgot:" + req.getRemoteAddr(), 10, 900);
        auth.requestReset(r.email());
        return Map.of("ok", true, "message", "If an account exists for that e-mail, a reset link is on its way.");
    }

    @PostMapping("/reset-password")
    public Map<String, Object> reset(@RequestBody ResetRequest r, HttpServletRequest req, HttpServletResponse res) {
        limiter.check("reset:" + req.getRemoteAddr(), 20, 900);
        long id = auth.resetPassword(r.token(), r.password());
        startSession(id, res);
        return me(id);
    }

    @GetMapping("/me")
    public Map<String, Object> me(Actor actor) {
        if (actor.isApiKey()) {
            return Map.of("apiKey", true, "workspaceId", actor.apiKeyWorkspaceId(), "role", actor.apiKeyRole());
        }
        return me(actor.userId());
    }

    private Map<String, Object> me(long userId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("user", auth.user(userId));
        m.put("workspaces", workspaces.forUser(userId));
        return m;
    }

    private void startSession(long userId, HttpServletResponse res) {
        res.addHeader(HttpHeaders.SET_COOKIE, cookie(auth.createSession(userId), auth.sessionSeconds()).toString());
    }

    private ResponseCookie cookie(String value, long maxAge) {
        return ResponseCookie.from(AuthFilter.COOKIE, value).httpOnly(true).secure(secureCookie).sameSite("Lax")
                .path("/").maxAge(maxAge).build();
    }
}
