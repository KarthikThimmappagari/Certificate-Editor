package app.certeditor.common;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/** All timestamps are stored as UTC wall-clock values and returned as ISO instants. */
public final class Times {
    private Times() { }

    public static Timestamp now() { return Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC)); }

    public static Timestamp plusSeconds(long s) { return Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC).plusSeconds(s)); }

    public static String iso(Timestamp t) { return t == null ? null : t.toLocalDateTime().toInstant(ZoneOffset.UTC).toString(); }

    public static Instant instant(Timestamp t) { return t == null ? null : t.toLocalDateTime().toInstant(ZoneOffset.UTC); }
}
