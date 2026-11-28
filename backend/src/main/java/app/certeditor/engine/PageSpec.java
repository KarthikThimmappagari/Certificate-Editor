package app.certeditor.engine;

import java.util.Locale;
import java.util.Map;

/** Physical page: size, orientation and margins, all in millimetres. */
public record PageSpec(String size, String orientation, double[] margin) {

    /** Portrait width x height in mm. CR80 is the standard ID-card size. */
    private static final Map<String, double[]> SIZES = Map.of(
            "A4", new double[]{210, 297},
            "A5", new double[]{148, 210},
            "LETTER", new double[]{215.9, 279.4},
            "LEGAL", new double[]{215.9, 355.6},
            "CR80", new double[]{54, 85.6});

    public PageSpec {
        size = size == null || !SIZES.containsKey(size.toUpperCase(Locale.ROOT)) ? "A4" : size.toUpperCase(Locale.ROOT);
        orientation = "LANDSCAPE".equalsIgnoreCase(orientation) ? "LANDSCAPE" : "PORTRAIT";
        if (margin == null || margin.length != 4) margin = new double[]{10, 10, 10, 10};
    }

    public static PageSpec of(String size, String orientation, String marginMm) {
        return new PageSpec(size, orientation, parseMargin(marginMm));
    }

    public static boolean isKnownSize(String size) {
        return size != null && SIZES.containsKey(size.toUpperCase(Locale.ROOT));
    }

    public double width() {
        double[] s = SIZES.get(size);
        return "LANDSCAPE".equals(orientation) ? s[1] : s[0];
    }

    public double height() {
        double[] s = SIZES.get(size);
        return "LANDSCAPE".equals(orientation) ? s[0] : s[1];
    }

    public double contentWidth() { return width() - margin[1] - margin[3]; }

    public double contentHeight() { return height() - margin[0] - margin[2]; }

    public String marginCss() {
        return mm(margin[0]) + " " + mm(margin[1]) + " " + mm(margin[2]) + " " + mm(margin[3]);
    }

    public String marginString() {
        return num(margin[0]) + " " + num(margin[1]) + " " + num(margin[2]) + " " + num(margin[3]);
    }

    public static double[] parseMargin(String s) {
        if (s == null || s.isBlank()) return null;
        String[] parts = s.trim().split("[\\s,]+");
        try {
            if (parts.length == 1) {
                double v = clamp(Double.parseDouble(parts[0]));
                return new double[]{v, v, v, v};
            }
            if (parts.length == 4) {
                return new double[]{clamp(Double.parseDouble(parts[0])), clamp(Double.parseDouble(parts[1])),
                        clamp(Double.parseDouble(parts[2])), clamp(Double.parseDouble(parts[3]))};
            }
        } catch (NumberFormatException ignored) { }
        return null;
    }

    private static double clamp(double v) { return Math.max(0, Math.min(60, v)); }

    public static String mm(double v) { return num(v) + "mm"; }

    public static String num(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.format(Locale.ROOT, "%.2f", v);
    }
}
