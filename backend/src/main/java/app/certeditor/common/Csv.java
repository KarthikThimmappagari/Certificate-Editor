package app.certeditor.common;

import java.io.IOException;
import java.io.Writer;
import java.util.List;

/** Minimal RFC 4180 CSV writer for exports. */
public final class Csv {
    private Csv() { }

    public static void row(Writer out, List<?> cells) throws IOException {
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) out.write(',');
            out.write(cell(cells.get(i)));
        }
        out.write("\r\n");
    }

    static String cell(Object o) {
        String s = o == null ? "" : o.toString();
        // Spreadsheet apps run cells starting with these as formulas; prefix a quote so exported
        // recipient-supplied text can never execute (CSV injection).
        if (!s.isEmpty() && "=+-@\t\r".indexOf(s.charAt(0)) >= 0) s = "'" + s;
        if (s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r")) s = "\"" + s.replace("\"", "\"\"") + "\"";
        return s;
    }
}
