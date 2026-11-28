package app.certeditor.engine;

import com.github.jknack.handlebars.Context;
import com.github.jknack.handlebars.Handlebars;
import com.github.jknack.handlebars.Helper;
import com.github.jknack.handlebars.Options;
import com.github.jknack.handlebars.TagType;
import com.github.jknack.handlebars.Template;
import com.github.jknack.handlebars.context.MapValueResolver;
import com.github.jknack.handlebars.io.AbstractTemplateLoader;
import com.github.jknack.handlebars.io.TemplateSource;
import org.springframework.stereotype.Component;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Renders certificate templates: HTML with Handlebars placeholders ({{recipientName}}) plus helpers.
 * Carried over from the ERP Report Designer; the ERP-only script functions and charts were removed
 * and a QR helper was added.
 *
 * Helpers:
 *   {{upper x}} {{lower x}} {{title x}}   case
 *   {{default x "—"}}                     fallback for blank values
 *   {{fixed x 2}}                         number with N decimals
 *   {{formatDate x "dd MMMM yyyy"}}       reformat a date (ISO, dd-MM-yyyy or dd/MM/yyyy input)
 *   {{today "dd-MM-yyyy"}}                current date
 *   {{dateInWords x}} {{numberInWords x}} words
 *   {{#eq a b}}…{{else}}…{{/eq}}          equality block
 *   {{img:name}} / {{#ifImage "name"}}    image library (rewritten by {@link #notation})
 *   {{{barcode x width=45 height=10}}}    Code 128 (mm)
 *   {{{qrCode x size=24}}}                QR code (mm)
 */
@Component
public class TemplateEngine {

    private static final int CACHE_LIMIT = 500;
    private static final DateTimeFormatter[] INPUT_DATES = {
            DateTimeFormatter.ISO_LOCAL_DATE, DateTimeFormatter.ofPattern("dd-MM-yyyy"),
            DateTimeFormatter.ofPattern("dd/MM/yyyy"), DateTimeFormatter.ofPattern("d-M-yyyy"),
            DateTimeFormatter.ofPattern("d/M/yyyy")};
    private static final Pattern IMG = Pattern.compile("\\{\\{\\s*img:([A-Za-z0-9_-]{1,60})\\s*}}");

    public static final String ASSETS = "__assets";

    /** Resolves a library image name to a data: URI, or "" when there is no such image. */
    public interface ImageSource {
        String dataUri(String name);
    }

    private final Handlebars handlebars;
    private final Map<String, Template> cache = new ConcurrentHashMap<>();

    public TemplateEngine() {
        // Partials are refused: a template must not be able to pull in files from the server.
        this.handlebars = new Handlebars(new AbstractTemplateLoader() {
            @Override
            public TemplateSource sourceAt(String location) throws IOException {
                throw new FileNotFoundException("Partials are not supported: " + location);
            }
        });
        handlebars.setPrettyPrint(false);
        registerHelpers();
    }

    /** {{img:name}} is shorthand for {{__img "name"}}. */
    public static String notation(String html) {
        return html == null ? "" : IMG.matcher(html).replaceAll("{{__img \"$1\"}}");
    }

    public String render(String templateHtml, Map<String, Object> model, ImageSource images) throws IOException {
        Template t = compile(templateHtml);
        Context ctx = Context.newBuilder(model).resolver(MapValueResolver.INSTANCE).build();
        if (images != null) ctx.data(ASSETS, images);
        try {
            return t.apply(ctx);
        } finally {
            ctx.destroy();
        }
    }

    /** Compiles (and caches) a template; throws HandlebarsException when the syntax is invalid. */
    public Template compile(String templateHtml) throws IOException {
        String source = notation(templateHtml);
        String key = sha256(source);
        Template t = cache.get(key);
        if (t == null) {
            t = handlebars.compileInline(source);
            if (cache.size() >= CACHE_LIMIT) cache.clear();
            cache.put(key, t);
        }
        return t;
    }

    private void registerHelpers() {
        handlebars.registerHelper("inc", (Object v, Options o) -> (long) num(v) + 1);
        handlebars.registerHelper("upper", (Object v, Options o) -> v == null ? "" : v.toString().toUpperCase(Locale.ROOT));
        handlebars.registerHelper("lower", (Object v, Options o) -> v == null ? "" : v.toString().toLowerCase(Locale.ROOT));
        handlebars.registerHelper("title", (Object v, Options o) -> v == null ? "" : titleCase(v.toString()));
        handlebars.registerHelper("default", (Object v, Options o) -> isBlank(v) ? o.param(0, "") : v);
        handlebars.registerHelper("fixed", (Object v, Options o) -> {
            if (isBlank(v)) return "";
            int digits = ((Number) o.param(0, 2)).intValue();
            try {
                return String.format(Locale.ROOT, "%." + Math.max(0, Math.min(6, digits)) + "f", Double.parseDouble(v.toString()));
            } catch (NumberFormatException e) {
                return v;
            }
        });
        handlebars.registerHelper("formatDate", (Object v, Options o) -> {
            LocalDate d = parseDate(v);
            if (d == null) return v == null ? "" : v;
            try {
                return d.format(DateTimeFormatter.ofPattern(o.param(0, "dd-MM-yyyy"), Locale.ENGLISH));
            } catch (IllegalArgumentException e) {
                return d.toString();
            }
        });
        handlebars.registerHelper("today", (Object v, Options o) -> {
            String pattern = v instanceof String s && !s.isBlank() ? s : "dd-MM-yyyy";
            return LocalDate.now().format(DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH));
        });
        handlebars.registerHelper("dateInWords", (Object v, Options o) -> {
            LocalDate d = parseDate(v);
            return d == null ? (v == null ? "" : v) : Words.date(d);
        });
        handlebars.registerHelper("numberInWords", (Object v, Options o) -> isBlank(v) ? "" : Words.number(Math.round(num(v))));
        handlebars.registerHelper("eq", (Helper<Object>) (a, o) -> {
            boolean eq = Objects.equals(a == null ? null : a.toString(), o.param(0, null) == null ? null : o.param(0).toString());
            if (o.tagType == TagType.SECTION) return eq ? o.fn() : o.inverse();
            return eq;
        });
        handlebars.registerHelper("__img", (Object name, Options o) -> {
            ImageSource images = o.data(ASSETS);
            return images == null ? "" : images.dataUri(String.valueOf(name));
        });
        handlebars.registerHelper("ifImage", (Object name, Options o) -> {
            ImageSource images = o.data(ASSETS);
            boolean has = images != null && !images.dataUri(String.valueOf(name)).isEmpty();
            return has ? o.fn() : o.inverse();
        });
        handlebars.registerHelper("barcode", (Object v, Options o) -> new Handlebars.SafeString(Barcode128.svg(
                v == null ? "" : v.toString(), num(o.hash("width", 45)), num(o.hash("height", 10)),
                !Boolean.FALSE.equals(o.hash("text", true)))));
        handlebars.registerHelper("qrCode", (Object v, Options o) -> isBlank(v) ? ""
                : new Handlebars.SafeString(QrCode.svg(v.toString(), num(o.hash("size", 24)))));
    }

    public static LocalDate parseDate(Object v) {
        if (v == null) return null;
        if (v instanceof LocalDate d) return d;
        String s = v.toString().trim();
        if (s.length() > 10 && s.charAt(10) == 'T') s = s.substring(0, 10);
        for (DateTimeFormatter f : INPUT_DATES) {
            try { return LocalDate.parse(s, f); } catch (DateTimeParseException ignored) { }
        }
        return null;
    }

    static double num(Object v) {
        if (v instanceof Number n) return n.doubleValue();
        try { return v == null ? 0 : Double.parseDouble(v.toString().trim()); } catch (NumberFormatException e) { return 0; }
    }

    private static boolean isBlank(Object v) {
        return v == null || v.toString().isBlank();
    }

    private static String titleCase(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        boolean up = true;
        for (char c : s.toCharArray()) {
            sb.append(up ? Character.toUpperCase(c) : Character.toLowerCase(c));
            up = Character.isWhitespace(c) || c == '-' || c == '.';
        }
        return sb.toString();
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
