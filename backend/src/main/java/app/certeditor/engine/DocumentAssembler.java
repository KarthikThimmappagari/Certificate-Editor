package app.certeditor.engine;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Attribute;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.parser.ParseSettings;
import org.jsoup.parser.Parser;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Wraps rendered record bodies in one printable HTML document: one .crs-page per sheet, @page
 * sized from the template, and a screen view that previews the paper. The result is sanitised:
 * templates are written by workspace editors, but the output is shown to everyone who opens a
 * certificate, so scripts and event handlers never make it through.
 *
 * <p>A record is one sheet unless its body has top-level {@code <div class="crs-break"></div>}
 * markers (a multi-page design, or a hand-written template): each part is then its own sheet, in
 * order, before the next record's. A top-level {@code <div class="crs-duplex"></div>} pads the record
 * to an even number of sheets, so double-sided printing starts every record on a new sheet.
 */
@Component
public class DocumentAssembler {

    private static final String BASE_CSS = """
            *{box-sizing:border-box}
            html,body{margin:0;padding:0}
            body{-webkit-print-color-adjust:exact;print-color-adjust:exact;color:#222}
            .crs-page{position:relative;page-break-after:always;break-after:page;overflow:hidden}
            .crs-page:last-child{page-break-after:auto;break-after:auto}
            .crs-break{page-break-before:always;break-before:page;height:0}
            .crs-duplex{display:none}
            img{max-width:100%}
            table{border-collapse:collapse}
            """;

    public String assemble(String title, PageSpec page, String templateCss, List<String> bodies) {
        return assemble(title, page, templateCss, bodies, "");
    }

    /** overlay: HTML added on top of every sheet (the PREVIEW mark on draft previews). */
    public String assemble(String title, PageSpec page, String templateCss, List<String> bodies, String overlay) {
        StringBuilder sb = new StringBuilder(4096);
        sb.append("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
                .append("<title>").append(Html.escape(title)).append("</title><style>")
                .append("@page{size:").append(PageSpec.mm(page.width())).append(' ').append(PageSpec.mm(page.height()))
                .append(";margin:").append(page.marginCss()).append("}")
                .append(BASE_CSS)
                // In print the @page margin applies; on screen each record is drawn as a sheet of paper.
                .append("@media screen{body{background:#e9ecef;padding:12px 0}.crs-page{background:#fff;margin:0 auto 16px;")
                .append("width:").append(PageSpec.mm(page.width())).append(";min-height:").append(PageSpec.mm(page.height()))
                .append(";padding:").append(page.marginCss()).append(";box-shadow:0 1px 6px rgba(0,0,0,.18)}}")
                .append(templateCss == null ? "" : templateCss)
                .append("</style></head><body>");
        for (String body : bodies) {
            for (String sheet : sheets(body)) {
                // A blank sheet (double-sided padding) needs content, or it collapses and is not printed.
                sb.append("<div class=\"crs-page\">").append(sheet.isBlank() ? "&#160;" : sheet).append(overlay).append("</div>");
            }
        }
        sb.append("</body></html>");
        return sanitize(sb.toString());
    }

    /**
     * One record's sheets: the body split at its top-level crs-break markers. Blank parts are dropped
     * (a page whose condition was false), and with a crs-duplex marker the count is made even.
     * A marker nested inside other elements is not a split point; its CSS asks the printer for a
     * page break there instead.
     */
    public static List<String> sheets(String body) {
        if (body == null) return List.of("");
        if (!body.contains("crs-break") && !body.contains("crs-duplex")) return List.of(body);
        Parser parser = Parser.htmlParser().settings(new ParseSettings(false, true));
        Document shell = Document.createShell("");
        shell.outputSettings().prettyPrint(false);
        List<Node> nodes = parser.parseFragmentInput(body, shell.body(), "");
        List<String> out = new ArrayList<>();
        boolean duplex = false;
        Element part = shell.body().appendElement("div");
        for (Node n : nodes) {
            if (n instanceof Element e && e.hasClass("crs-break")) {
                out.add(part.html());
                part = shell.body().appendElement("div");
            } else if (n instanceof Element e && e.hasClass("crs-duplex")) {
                duplex = true;
            } else {
                part.appendChild(n);
            }
        }
        out.add(part.html());
        out.removeIf(String::isBlank);
        if (out.isEmpty()) out.add("");
        if (duplex && out.size() % 2 == 1) out.add("");
        return out;
    }

    /** Case-preserving parse: SVG attributes such as viewBox must survive for the PDF renderer. */
    public static Document parse(String html) {
        Parser parser = Parser.htmlParser().settings(new ParseSettings(false, true));
        return Jsoup.parse(html, "", parser);
    }

    public String sanitize(String html) {
        Document doc = parse(html);
        doc.select("script, iframe, frame, frameset, object, embed, applet, base, link, form, "
                + "meta[http-equiv], noscript, template").remove();
        for (Element el : doc.getAllElements()) {
            List<String> drop = new ArrayList<>();
            for (Attribute a : el.attributes()) {
                String name = a.getKey().toLowerCase(Locale.ROOT);
                String value = a.getValue() == null ? "" : a.getValue().replaceAll("\\s", "").toLowerCase(Locale.ROOT);
                if (name.startsWith("on") || name.equals("srcdoc") || name.equals("formaction")) {
                    drop.add(a.getKey());
                } else if ((name.equals("href") || name.equals("src") || name.endsWith(":href") || name.equals("action"))
                        && (value.startsWith("javascript:") || value.startsWith("vbscript:")
                        || (value.startsWith("data:") && !value.startsWith("data:image/")))) {
                    drop.add(a.getKey());
                } else if (name.equals("style") && (value.contains("expression(") || value.contains("javascript:"))) {
                    drop.add(a.getKey());
                }
            }
            drop.forEach(el::removeAttr);
        }
        doc.outputSettings().prettyPrint(false);
        return doc.outerHtml();
    }
}
