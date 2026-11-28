package app.certeditor.template;

import app.certeditor.asset.AssetService;
import app.certeditor.auth.AuthService;
import app.certeditor.common.ApiException;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Validates and normalises certificate input against a template's fields. The single-certificate
 * form, CSV/XLSX batches and the public API all go through {@link #validate}, so the same rules
 * apply everywhere. Dates are normalised to yyyy-MM-dd, numbers to plain decimals, dropdown values
 * to the option's exact spelling, and image values to "asset:{id}".
 */
@Component
public class FieldValidator {
    public static final Pattern KEY = Pattern.compile("^[a-zA-Z][A-Za-z0-9_]{0,39}$");
    private static final Set<String> RESERVED = Set.of("certificate", "org", "meta", "this", "else", "if", "unless", "each", "with", "img",
            "true", "false", "null", "lookup", "log");
    private static final DateTimeFormatter[] DATES = {
            DateTimeFormatter.ISO_LOCAL_DATE, DateTimeFormatter.ofPattern("d-M-uuuu"), DateTimeFormatter.ofPattern("d/M/uuuu"),
            DateTimeFormatter.ofPattern("d.M.uuuu"), DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("d MMMM uuuu", Locale.ENGLISH), DateTimeFormatter.ofPattern("MMMM d, uuuu", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("uuuu/M/d")};

    public record Result(Map<String, Object> values, Map<String, String> errors) {
        public boolean ok() { return errors.isEmpty(); }
    }

    private final AssetService assets;

    public FieldValidator(AssetService assets) { this.assets = assets; }

    /** Checks a template's field list itself (when a draft is saved or published). */
    public void checkDefinitions(List<FieldDef> fields) {
        Map<String, String> errors = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        if (fields.size() > 100) errors.put("fields", "A template can have up to 100 fields.");
        for (int i = 0; i < fields.size(); i++) {
            FieldDef f = fields.get(i);
            String where = "fields[" + i + "]";
            if (f.key() == null || !KEY.matcher(f.key()).matches()) {
                errors.put(where + ".key", "Field key '" + f.key() + "' must start with a letter and use only letters, digits and _ (max 40).");
                continue;
            }
            if (RESERVED.contains(f.key())) errors.put(where + ".key", "'" + f.key() + "' is a reserved name. Choose another key.");
            if (!seen.add(f.key().toLowerCase(Locale.ROOT))) errors.put(where + ".key", "The key '" + f.key() + "' is used twice.");
            if (!FieldDef.TYPES.contains(f.type())) errors.put(where + ".type", "Field '" + f.key() + "' has an unknown type '" + f.type() + "'.");
            if ("select".equals(f.type()) && (f.options() == null || f.options().stream().allMatch(o -> o == null || o.isBlank()))) {
                errors.put(where + ".options", "Dropdown '" + f.labelOrKey() + "' needs at least one option.");
            }
            if (f.defaultValue() != null && !f.defaultValue().isBlank() && !"image".equals(f.type())) {
                String err = check(f, f.defaultValue().trim(), 0L, new LinkedHashMap<>(), true);
                if (err != null) errors.put(where + ".defaultValue", "Default for '" + f.labelOrKey() + "': " + err);
            }
        }
        if (!errors.isEmpty()) throw ApiException.invalid("Some fields need attention.", errors);
    }

    public Result validate(long workspaceId, List<FieldDef> fields, Map<String, ?> input) {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, String> errors = new LinkedHashMap<>();
        Map<String, ?> in = input == null ? Map.of() : input;
        for (FieldDef f : fields) {
            Object raw = in.get(f.key());
            String v = raw == null ? "" : raw.toString().trim();
            if (v.isEmpty() && f.defaultValue() != null && !f.defaultValue().isBlank()) v = f.defaultValue().trim();
            if (v.isEmpty()) {
                if (f.required()) errors.put(f.key(), f.labelOrKey() + " is required.");
                else out.put(f.key(), "");
                continue;
            }
            String err = check(f, v, workspaceId, out, false);
            if (err != null) errors.put(f.key(), f.labelOrKey() + ": " + err);
        }
        return new Result(out, errors);
    }

    /** Validates one non-blank value; on success puts the normalised value into out. */
    private String check(FieldDef f, String v, long workspaceId, Map<String, Object> out, boolean definitionOnly) {
        switch (f.type()) {
            case "text" -> {
                if (v.length() > f.maxLen()) return "is too long (" + v.length() + " characters, the limit is " + f.maxLen() + ").";
                out.put(f.key(), v);
            }
            case "email" -> {
                if (!AuthService.EMAIL.matcher(v).matches()) return "'" + v + "' is not a valid e-mail address.";
                out.put(f.key(), v.toLowerCase(Locale.ROOT));
            }
            case "date" -> {
                LocalDate d = parseDate(v);
                if (d == null) return "'" + v + "' is not a date. Use YYYY-MM-DD, e.g. 2026-03-31 (DD-MM-YYYY also works).";
                out.put(f.key(), d.toString());
            }
            case "number" -> {
                BigDecimal n;
                try { n = new BigDecimal(v.replace(",", "")); } catch (NumberFormatException e) { return "'" + v + "' is not a number."; }
                if (f.min() != null && n.doubleValue() < f.min()) return "must be at least " + fmt(f.min()) + ".";
                if (f.max() != null && n.doubleValue() > f.max()) return "must be at most " + fmt(f.max()) + ".";
                out.put(f.key(), n.stripTrailingZeros().toPlainString());
            }
            case "select" -> {
                List<String> opts = f.options() == null ? List.of() : f.options();
                String match = opts.stream().filter(o -> o != null && o.trim().equalsIgnoreCase(v)).findFirst().orElse(null);
                if (match == null) return "'" + v + "' is not one of the choices (" + String.join(", ", opts) + ").";
                out.put(f.key(), match.trim());
            }
            case "image" -> {
                if (definitionOnly) return null;
                Matcher m = AssetService.REF.matcher(v);
                if (m.matches()) {
                    if (!assets.exists(workspaceId, Long.parseLong(m.group(1)))) return "the uploaded image was not found.";
                    out.put(f.key(), v);
                } else if (AssetService.NAME.matcher(v).matches()) {
                    Long id = assets.idByName(workspaceId, v);
                    if (id == null) return "there is no image named '" + v + "' in the image library.";
                    out.put(f.key(), "asset:" + id);
                } else {
                    return "use the name of an image from the image library, or upload one.";
                }
            }
            default -> { return "unknown field type."; }
        }
        return null;
    }

    public static LocalDate parseDate(String v) {
        String s = v.trim();
        if (s.length() > 10 && s.charAt(10) == 'T') s = s.substring(0, 10);
        for (DateTimeFormatter f : DATES) {
            try { return LocalDate.parse(s, f.withResolverStyle(java.time.format.ResolverStyle.STRICT)); } catch (DateTimeParseException ignored) { }
        }
        return null;
    }

    private static String fmt(double d) { return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d); }
}
