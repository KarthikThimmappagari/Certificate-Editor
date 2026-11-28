package app.certeditor.auth;

import app.certeditor.common.ApiException;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Fixed-window limiter for sign-in and password-reset attempts (per instance). */
@Component
public class RateLimiter {
    private record Window(long start, int count) { }

    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    public void check(String key, int max, long windowSeconds) {
        long now = System.currentTimeMillis();
        Window w = windows.compute(key, (k, cur) -> cur == null || now - cur.start > windowSeconds * 1000
                ? new Window(now, 1) : new Window(cur.start, cur.count + 1));
        if (windows.size() > 50_000) windows.clear();
        if (w.count > max) {
            throw new ApiException(429, "too_many_attempts", "Too many attempts. Please wait a few minutes and try again.");
        }
    }
}
