package app.certeditor.engine;

/** Code 128 (set B) as inline SVG, for admission numbers on ID cards. No external library needed. */
public final class Barcode128 {

    /** Bar/space module widths for symbol values 0..105, then STOP. */
    static final String[] PATTERNS = {
            "212222", "222122", "222221", "121223", "121322", "131222", "122213", "122312", "132212", "221213",
            "221312", "231212", "112232", "122132", "122231", "113222", "123122", "123221", "223211", "221132",
            "221231", "213212", "223112", "312131", "311222", "321122", "321221", "312212", "322112", "322211",
            "212123", "212321", "232121", "111323", "131123", "131321", "112313", "132113", "132311", "211313",
            "231113", "231311", "112133", "112331", "132131", "113123", "113321", "133121", "313121", "211331",
            "231131", "213113", "213311", "213131", "311123", "311321", "331121", "312113", "312311", "332111",
            "314111", "221411", "431111", "111224", "111422", "121124", "121421", "141122", "141221", "112214",
            "112412", "122114", "122411", "142112", "142211", "241211", "221114", "413111", "241112", "134111",
            "111242", "121142", "121241", "114212", "124112", "124211", "411212", "421112", "421211", "212141",
            "214121", "412121", "111143", "111341", "131141", "114113", "114311", "411113", "411311", "113141",
            "114131", "311141", "411131", "211412", "211214", "211232", "2331112"};
    private static final int START_B = 104;
    private static final int STOP = 106;

    private Barcode128() { }

    /** Symbol values for the text, including start, checksum and stop. Characters outside ASCII 32..126 become '?'. */
    static int[] encode(String text) {
        int[] codes = new int[text.length() + 3];
        codes[0] = START_B;
        long sum = START_B;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            int v = (ch >= 32 && ch <= 126) ? ch - 32 : '?' - 32;
            codes[i + 1] = v;
            sum += (long) v * (i + 1);
        }
        codes[text.length() + 1] = (int) (sum % 103);
        codes[text.length() + 2] = STOP;
        return codes;
    }

    public static String svg(String text, double widthMm, double heightMm, boolean showText) {
        if (text == null || text.isEmpty()) return "";
        int[] codes = encode(text);
        int modules = 20; // quiet zones, 10 modules each side
        for (int c : codes) for (char w : PATTERNS[c].toCharArray()) modules += w - '0';
        double textH = showText ? 3.2 : 0;
        StringBuilder sb = new StringBuilder();
        sb.append("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"").append(PageSpec.mm(widthMm))
                .append("\" height=\"").append(PageSpec.mm(heightMm + textH))
                .append("\" viewBox=\"0 0 ").append(modules).append(' ').append(PageSpec.num((heightMm + textH) * modules / widthMm))
                .append("\" preserveAspectRatio=\"none\" shape-rendering=\"crispEdges\">");
        double barH = heightMm * modules / widthMm;
        int x = 10;
        for (int c : codes) {
            String p = PATTERNS[c];
            for (int i = 0; i < p.length(); i++) {
                int w = p.charAt(i) - '0';
                if (i % 2 == 0) {
                    sb.append("<rect x=\"").append(x).append("\" y=\"0\" width=\"").append(w)
                            .append("\" height=\"").append(PageSpec.num(barH)).append("\" fill=\"#000\"/>");
                }
                x += w;
            }
        }
        if (showText) {
            sb.append("<text x=\"").append(modules / 2).append("\" y=\"").append(PageSpec.num(barH + textH * modules / widthMm * 0.85))
                    .append("\" font-size=\"").append(PageSpec.num(2.6 * modules / widthMm))
                    .append("\" text-anchor=\"middle\" font-family=\"monospace\">")
                    .append(Html.escape(text)).append("</text>");
        }
        return sb.append("</svg>").toString();
    }
}
