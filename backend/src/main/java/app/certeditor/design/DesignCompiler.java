package app.certeditor.design;

import com.fasterxml.jackson.databind.JsonNode;
import app.certeditor.engine.Html;
import app.certeditor.engine.PageSpec;
import org.springframework.stereotype.Component;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns the designer's model (design_json) into the stored template: an HTML body with
 * Handlebars placeholders, plus its CSS and page settings.
 *
 * design_json shape (see frontend/src/design/blocks.js for every block's props):
 * <pre>
 * { "page":  {"size":"A4","orientation":"PORTRAIT","margin":[10,10,10,10]},
 *   "theme": {"fontFamily":"Arial","fontSize":12,"textColor":"#222","primaryColor":"#1f3a93","lineHeight":1.4,
 *             "border":{"style":"double","width":3,"color":"#333","padding":6,"radius":0,"fullHeight":false},
 *             "watermark":{"type":"logo|text|none","text":"","opacity":0.07,"sizeMm":110},
 *             "customCss":""},
 *   "pages":[{"id":"p1","name":"Front","showIf":"","blocks":[
 *       {"id":"b1","type":"header","hidden":false,"showIf":"student.photoUrl","style":{...},"props":{...}}]},
 *     {"id":"p2","name":"Back","showIf":"","blocks":[...]}] }
 * </pre>
 * A design saved before pages existed has a single "blocks" list instead of "pages": it is one page.
 *
 * <p><b>Pages.</b> Each page is its own frame (border, background and watermark repeat on it) and
 * starts a new sheet: pages are separated by a top-level {@code <div class="crs-break">}, which
 * {@link app.certeditor.engine.DocumentAssembler} turns into separate sheets for every
 * record. A page with a showIf is printed only when that field has a value. A "pagebreak" block does
 * the same in the middle of a page's blocks (top level only). With {@code page.duplex} each record is
 * padded to an even number of sheets, so double-sided printing starts every student on a new sheet.
 * Layout uses tables only: the PDF renderer does not implement flexbox or grid.
 *
 * Everything an author types is HTML-escaped except the {{placeholders}} themselves, which
 * Handlebars escapes when it fills them in. Only the "html" block is passed through raw, and
 * the rendered output is sanitised anyway (see DocumentAssembler).
 */
@Component
public class DesignCompiler {

    public record Compiled(String html, String css, PageSpec page) { }

    /** {{path}}, {{{path}}} or {{helper args}}: never escaped, so Handlebars sees them intact. */
    private static final Pattern TOKEN = Pattern.compile("\\{\\{\\{?[^{}]*}?}}");
    private static final Pattern SLUG = Pattern.compile("^[a-z][a-z0-9_]{0,29}$");
    /** Web addresses a QR block may encode: http(s), no quotes, braces, spaces or backslashes. */
    static final Pattern QR_URL = Pattern.compile("^https?://[A-Za-z0-9._~:/?#\\[\\]@!$&'()*+,;=%-]{1,500}$");
    private static final Pattern PATH = Pattern.compile("^@?[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)*$");
    private static final Pattern COLOR = Pattern.compile("^(#[0-9a-fA-F]{3,8}|[a-zA-Z]{3,20}|rgba?\\([0-9.,\\s%]+\\))$");
    private static final int MAX_DEPTH = 2;
    /** Blocks inside columns never open a frame (page breaks are ignored there). */
    private static final JsonNode NO_THEME = com.fasterxml.jackson.databind.node.MissingNode.getInstance();
    private static final Pattern BOLD = Pattern.compile("\\*\\*([^*\\n]+?)\\*\\*");
    private static final Pattern ASSET_NAME = Pattern.compile("^[A-Za-z0-9_-]{1,60}$");

    public Compiled compile(JsonNode design) {
        if (design == null || !design.isObject()) throw new IllegalArgumentException("design must be a JSON object");
        JsonNode pageNode = design.path("page");
        PageSpec page = new PageSpec(pageNode.path("size").asText("A4"), pageNode.path("orientation").asText("PORTRAIT"),
                margin(pageNode.path("margin")));
        JsonNode theme = design.path("theme");

        StringBuilder html = new StringBuilder();
        JsonNode border = theme.path("border");
        String borderStyle = border.path("style").asText("none");
        boolean framed = !"none".equals(borderStyle) && oneOf(borderStyle, "solid", "double", "dashed", "dotted", "groove", "ridge");
        if (pageNode.path("duplex").asBoolean(false)) html.append(DUPLEX_MARK);
        JsonNode pages = design.path("pages");
        if (!pages.isArray() || pages.isEmpty()) {
            appendPage(html, design.path("blocks"), theme, false);
        } else {
            boolean first = true;
            for (JsonNode pg : pages) {
                String showIf = pg.path("showIf").asText("").trim();
                boolean conditional = !showIf.isEmpty() && PATH.matcher(showIf).matches();
                if (conditional) html.append("{{#if ").append(showIf).append("}}");
                // Every page but the first starts a new sheet. An empty sheet in front of the first
                // printed page (when page 1 is conditional and absent) is dropped by the assembler.
                appendPage(html, pg.path("blocks"), theme, !first);
                if (conditional) html.append("{{/if}}");
                first = false;
            }
        }

        return new Compiled(html.toString(), css(page, theme, framed), page);
    }

    /** Separates sheets within one record. Must stay top level: the assembler splits on it. */
    public static final String BREAK = "<div class=\"crs-break\"></div>";
    /** Present at the top of a record: pad it to an even number of sheets (double-sided printing). */
    public static final String DUPLEX_MARK = "<div class=\"crs-duplex\"></div>";

    /** One page: its own frame, background and watermark, preceded by a sheet break unless first. */
    private void appendPage(StringBuilder html, JsonNode blocks, JsonNode theme, boolean newSheet) {
        if (newSheet) html.append(BREAK);
        openFrame(html, theme);
        appendBlocks(html, blocks, 0, theme);
        html.append("</div>");
    }

    private void openFrame(StringBuilder html, JsonNode theme) {
        html.append("<div class=\"crs-frame\">");
        appendBackground(html, theme.path("background"));
        appendWatermark(html, theme.path("watermark"));
    }

    // ---------------------------------------------------------------- CSS

    private String css(PageSpec page, JsonNode theme, boolean framed) {
        StringBuilder css = new StringBuilder();
        String font = fontFamily(theme.path("fontFamily").asText("Arial, Helvetica, sans-serif"));
        double fontSize = clamp(theme.path("fontSize").asDouble(12), 6, 30);
        String text = color(theme.path("textColor").asText("#222222"), "#222222");
        String primary = color(theme.path("primaryColor").asText("#1f3a93"), "#1f3a93");
        double lineHeight = clamp(theme.path("lineHeight").asDouble(1.4), 1, 3);

        css.append(".crs-page{font-family:").append(font).append(";font-size:").append(PageSpec.num(fontSize))
                .append("px;color:").append(text).append(";line-height:").append(PageSpec.num(lineHeight)).append("}");

        JsonNode b = theme.path("border");
        css.append(".crs-frame{position:relative");
        if (framed) {
            double w = clamp(b.path("width").asDouble(2), 0.5, 12);
            double pad = clamp(b.path("padding").asDouble(6), 0, 30);
            css.append(";border:").append(PageSpec.num(w)).append("px ").append(b.path("style").asText())
                    .append(' ').append(color(b.path("color").asText("#333333"), "#333333"))
                    .append(";padding:").append(PageSpec.mm(pad));
            double radius = clamp(b.path("radius").asDouble(0), 0, 20);
            if (radius > 0) css.append(";border-radius:").append(PageSpec.mm(radius));
        }
        if (b.path("fullHeight").asBoolean(false)) {
            // One millimetre of slack so rounding never spills the frame onto a second sheet.
            css.append(";min-height:").append(PageSpec.mm(Math.max(10, page.contentHeight() - 1)));
        }
        css.append("}");

        css.append(".crs-block{margin:0 0 2mm 0}")
                .append(".crs-header{width:100%;border-collapse:collapse}")
                .append(".crs-header td{vertical-align:middle;padding:0}")
                .append(".crs-header .crs-name{font-weight:bold;color:").append(primary).append(";line-height:1.15}")
                .append(".crs-header .crs-line{margin:0}")
                .append(".crs-title{text-align:center;font-weight:bold}")
                .append(".crs-kv{width:100%;border-collapse:collapse;table-layout:fixed}")
                .append(".crs-kv td{padding:1.2mm 1mm;vertical-align:top}")
                .append(".crs-kv td.crs-l{font-weight:bold}")
                .append(".crs-kv.crs-bordered td{border:1px solid #999}")
                .append(".crs-kv td.crs-v-underline{border-bottom:1px solid #444}")
                .append(".crs-kv td.crs-v-dotted{border-bottom:1px dotted #444}")
                .append(".crs-val{font-weight:bold}")
                .append(".crs-val-underline{font-weight:bold;border-bottom:1px solid #444;padding:0 2mm}")
                .append(".crs-val-dotted{font-weight:bold;border-bottom:1px dotted #444;padding:0 2mm}")
                .append(".crs-table{width:100%;border-collapse:collapse;table-layout:fixed}")
                .append(".crs-table th,.crs-table td{border:1px solid #9a9a9a;padding:1.2mm 1.5mm}")
                .append(".crs-table th{font-weight:bold}")
                .append(".crs-table tr.crs-foot td{font-weight:bold;background:#f2f2f2}")
                .append(".crs-table-caption{font-weight:bold;text-align:center;padding:1.2mm;border:1px solid #9a9a9a;border-bottom:0}")
                .append(".crs-remarks-box{border:1px solid #9a9a9a;padding:2mm}")
                .append(".crs-sign{width:100%;border-collapse:collapse;table-layout:fixed}")
                .append(".crs-sign td{text-align:center;vertical-align:bottom;padding:0 2mm}")
                .append(".crs-sign img{max-height:14mm}")
                .append(".crs-sign .crs-sign-line{border-top:1px solid #444;padding-top:1mm}")
                .append(".crs-cols{width:100%;border-collapse:collapse;table-layout:fixed}")
                .append(".crs-cols>tbody>tr>td{vertical-align:top;padding:0}")
                .append(".crs-watermark{position:absolute;z-index:0;text-align:center}")
                .append(".crs-frame>.crs-block{position:relative;z-index:1}")
                .append(".crs-footer{font-size:0.85em;color:#555}");

        String custom = theme.path("customCss").asText("");
        if (!custom.isBlank()) css.append(custom.replace("</", "<\\/"));
        return css.toString();
    }

    // ---------------------------------------------------------------- blocks

    private void appendBlocks(StringBuilder html, JsonNode blocks, int depth, JsonNode theme) {
        if (!blocks.isArray()) return;
        for (JsonNode block : blocks) {
            if (block.path("hidden").asBoolean(false)) continue;
            String showIf = block.path("showIf").asText("").trim();
            boolean conditional = !showIf.isEmpty() && PATH.matcher(showIf).matches();
            if ("pagebreak".equals(block.path("type").asText())) {
                // Only between top-level blocks: a break inside columns would split a table in two.
                if (depth > 0) continue;
                if (conditional) html.append("{{#if ").append(showIf).append("}}");
                html.append("</div>").append(BREAK);
                openFrame(html, theme);
                if (conditional) html.append("{{/if}}");
                continue;
            }
            if (conditional) html.append("{{#if ").append(showIf).append("}}");
            html.append("<div class=\"crs-block crs-").append(safeClass(block.path("type").asText()))
                    .append("\" style=\"").append(blockStyle(block.path("style"))).append("\">");
            appendBlock(html, block, depth);
            html.append("</div>");
            if (conditional) html.append("{{/if}}");
        }
    }

    private void appendBlock(StringBuilder html, JsonNode block, int depth) {
        JsonNode p = block.path("props");
        switch (block.path("type").asText()) {
            case "header" -> header(html, p);
            case "title" -> title(html, p);
            case "fields" -> fields(html, p);
            case "paragraph" -> paragraph(html, p);
            case "staticTable" -> staticTable(html, p);
            case "remarks" -> remarks(html, p);
            case "signatures" -> signatures(html, p);
            case "image" -> image(html, p);
            case "barcode" -> barcode(html, p);
            case "qr" -> qr(html, p);
            case "spacer" -> html.append("<div style=\"height:").append(PageSpec.mm(clamp(p.path("heightMm").asDouble(6), 0, 200))).append("\"></div>");
            case "divider" -> html.append("<div style=\"border-top:").append(PageSpec.num(clamp(p.path("thickness").asDouble(1), 0.5, 10)))
                    .append("px ").append(oneOf(p.path("lineStyle").asText("solid"), "solid", "dashed", "dotted", "double") ? p.path("lineStyle").asText("solid") : "solid")
                    .append(' ').append(color(p.path("color").asText("#444444"), "#444444")).append("\"></div>");
            case "footer" -> html.append("<div class=\"crs-footer\">").append(richText(p.path("text").asText(""), null)).append("</div>");
            case "html" -> html.append(p.path("html").asText(""));
            case "columns" -> columns(html, p, depth);
            default -> { /* unknown block types are skipped so an old server ignores newer designs gracefully */ }
        }
    }

    private void header(StringBuilder html, JsonNode p) {
        String layout = p.path("layout").asText("logo-left");
        double logoH = clamp(p.path("logoHeightMm").asDouble(22), 5, 80);
        String logo = logoImg(p, logoH);
        boolean photo = p.path("showPhoto").asBoolean(false);
        String photoCell = photo ? photoImg(p) : "";
        double sideW = Math.max(logoH * 1.25, photo ? clamp(p.path("photoWidthMm").asDouble(24), 10, 60) : 0);

        StringBuilder text = new StringBuilder();
        text.append("<div class=\"crs-name\" style=\"font-size:").append(PageSpec.num(clamp(p.path("nameSize").asDouble(24), 8, 60))).append("px");
        String nameColor = p.path("nameColor").asText("");
        if (!nameColor.isBlank()) text.append(";color:").append(color(nameColor, "#1f3a93"));
        String nameFont = p.path("nameFont").asText("");
        if (!nameFont.isBlank()) text.append(";font-family:").append(fontFamily(nameFont));
        text.append("\">").append(richText(p.path("name").asText("{{org.name}}"), null)).append("</div>");
        double lineSize = clamp(p.path("lineSize").asDouble(11), 6, 30);
        for (JsonNode line : p.path("lines")) {
            if (line.asText("").isBlank()) continue;
            text.append("<div class=\"crs-line\" style=\"font-size:").append(PageSpec.num(lineSize)).append("px\">")
                    .append(richText(line.asText(), null)).append("</div>");
        }

        html.append("<table class=\"crs-header\"><tr>");
        switch (layout) {
            case "logo-center" -> {
                html.append("<td style=\"text-align:center\">");
                if (!logo.isEmpty()) html.append("<div>").append(logo).append("</div>");
                html.append(text).append("</td>");
                if (photo) html.append("<td style=\"width:").append(PageSpec.mm(sideW)).append(";text-align:right\">").append(photoCell).append("</td>");
            }
            case "logo-right" -> {
                html.append("<td style=\"width:").append(PageSpec.mm(sideW)).append("\">").append(photoCell).append("</td>")
                        .append("<td style=\"text-align:center\">").append(text).append("</td>")
                        .append("<td style=\"width:").append(PageSpec.mm(sideW)).append(";text-align:right\">").append(logo).append("</td>");
            }
            case "text-only" -> {
                html.append("<td style=\"text-align:center\">").append(text).append("</td>");
                if (photo) html.append("<td style=\"width:").append(PageSpec.mm(sideW)).append(";text-align:right\">").append(photoCell).append("</td>");
            }
            case "logo-left-text-left" -> {
                html.append("<td style=\"width:").append(PageSpec.mm(sideW)).append("\">").append(logo).append("</td>")
                        .append("<td style=\"text-align:left;padding-left:3mm\">").append(text).append("</td>");
                if (photo) html.append("<td style=\"width:").append(PageSpec.mm(sideW)).append(";text-align:right\">").append(photoCell).append("</td>");
            }
            default -> // logo-left: logo, centred text, and an equal-width right cell (photo or blank) to keep the text centred
                    html.append("<td style=\"width:").append(PageSpec.mm(sideW)).append("\">").append(logo).append("</td>")
                            .append("<td style=\"text-align:center\">").append(text).append("</td>")
                            .append("<td style=\"width:").append(PageSpec.mm(sideW)).append(";text-align:right\">").append(photoCell).append("</td>");
        }
        html.append("</tr></table>");
        if (p.path("rule").asBoolean(true)) {
            html.append("<div style=\"margin-top:2mm;border-top:").append(PageSpec.num(clamp(p.path("ruleThickness").asDouble(2), 0.5, 8)))
                    .append("px solid ").append(color(p.path("ruleColor").asText("#444444"), "#444444")).append("\"></div>");
        }
    }

    private String logoImg(JsonNode p, double heightMm) {
        String source = p.path("logoSource").asText("org");
        String style = "height:" + PageSpec.mm(heightMm) + ";max-width:" + PageSpec.mm(heightMm * 2.2);
        if ("upload".equals(source)) {
            String data = p.path("logoData").asText("");
            return data.startsWith("data:image/") ? "<img src=\"" + Html.escape(data) + "\" style=\"" + style + "\" alt=\"logo\"/>" : "";
        }
        if ("asset".equals(source)) return assetImg(p.path("logoAsset").asText(""), style, "logo");
        if ("none".equals(source)) return "";
        return "{{#if org.logoUrl}}<img src=\"{{org.logoUrl}}\" style=\"" + style + "\" alt=\"logo\"/>{{/if}}";
    }

    private String photoImg(JsonNode p) {
        String field = path(p.path("photoField").asText("photo"), "photo");
        double w = clamp(p.path("photoWidthMm").asDouble(24), 10, 60), h = clamp(p.path("photoHeightMm").asDouble(30), 10, 80);
        return "{{#if " + field + "}}<img src=\"{{" + field + "}}\" style=\"width:" + PageSpec.mm(w) + ";height:" + PageSpec.mm(h)
                + ";border:1px solid #999;object-fit:cover\" alt=\"photo\"/>{{/if}}";
    }

    private void title(StringBuilder html, JsonNode p) {
        html.append("<div class=\"crs-title\" style=\"font-size:").append(PageSpec.num(clamp(p.path("size").asDouble(18), 8, 60))).append("px");
        if (p.path("underline").asBoolean(false)) html.append(";text-decoration:underline");
        String c = p.path("color").asText("");
        if (!c.isBlank()) html.append(";color:").append(color(c, "#222222"));
        double ls = clamp(p.path("letterSpacing").asDouble(0), 0, 10);
        if (ls > 0) html.append(";letter-spacing:").append(PageSpec.num(ls)).append("px");
        html.append("\">").append(richText(p.path("text").asText(""), null)).append("</div>");
        String sub = p.path("subtitle").asText("");
        if (!sub.isBlank()) html.append("<div style=\"text-align:center;font-weight:bold\">").append(richText(sub, null)).append("</div>");
    }

    private void fields(StringBuilder html, JsonNode p) {
        int cols = (int) clamp(p.path("columns").asInt(2), 1, 4);
        double labelPct = clamp(p.path("labelWidthPct").asDouble(40), 10, 80);
        String sep = p.path("separator").asText(":");
        String valueStyle = p.path("valueStyle").asText("plain");
        String vClass = "underline".equals(valueStyle) ? "crs-v-underline" : "dotted".equals(valueStyle) ? "crs-v-dotted" : "";
        boolean bold = p.path("labelBold").asBoolean(true);

        html.append("<table class=\"crs-kv").append(p.path("bordered").asBoolean(false) ? " crs-bordered" : "").append("\"><colgroup>");
        double colPct = 100.0 / cols;
        for (int c = 0; c < cols; c++) {
            html.append("<col style=\"width:").append(PageSpec.num(colPct * labelPct / 100)).append("%\"/>")
                    .append("<col style=\"width:").append(PageSpec.num(colPct * (100 - labelPct) / 100)).append("%\"/>");
        }
        html.append("</colgroup>");
        JsonNode items = p.path("items");
        int n = items.isArray() ? items.size() : 0;
        for (int i = 0; i < n; i += cols) {
            html.append("<tr>");
            for (int c = 0; c < cols; c++) {
                if (i + c < n) {
                    JsonNode it = items.get(i + c);
                    html.append("<td class=\"crs-l\"").append(bold ? "" : " style=\"font-weight:normal\"").append(">")
                            .append(richText(it.path("label").asText(""), null)).append("</td>")
                            .append("<td class=\"").append(vClass).append("\">")
                            .append(sep.isBlank() ? "" : Html.escape(sep) + " ")
                            .append(valueExpr(it.path("value").asText(""))).append("</td>");
                } else {
                    html.append("<td></td><td></td>");
                }
            }
            html.append("</tr>");
        }
        html.append("</table>");
    }

    private void paragraph(StringBuilder html, JsonNode p) {
        String highlight = p.path("highlightValues").asText("bold");
        String cls = switch (highlight) {
            case "underline" -> "crs-val-underline";
            case "dotted" -> "crs-val-dotted";
            case "none" -> null;
            default -> "crs-val";
        };
        double lh = clamp(p.path("lineHeight").asDouble(2), 1, 4);
        html.append("<div style=\"line-height:").append(PageSpec.num(lh));
        if (p.path("italic").asBoolean(false)) html.append(";font-style:italic");
        if (p.path("justify").asBoolean(false)) html.append(";text-align:justify");
        html.append("\">").append(richText(p.path("text").asText(""), cls)).append("</div>");
    }

    private void staticTable(StringBuilder html, JsonNode p) {
        String headerBg = color(p.path("headerBg").asText("#d9d9d9"), "#d9d9d9");
        JsonNode headers = p.path("headers");
        double fs = p.path("fontSize").asDouble(0);
        String fontStyle = fs > 0 ? "font-size:" + PageSpec.num(clamp(fs, 6, 24)) + "px" : "";
        String caption = p.path("caption").asText("");
        if (!caption.isBlank()) {
            html.append("<div class=\"crs-table-caption\" style=\"background:").append(headerBg).append(';').append(fontStyle)
                    .append("\">").append(richText(caption, null)).append("</div>");
        }
        html.append("<table class=\"crs-table\" style=\"").append(fontStyle).append("\">");
        if (headers.size() > 0) {
            html.append("<tr>");
            for (JsonNode h : headers) html.append("<th style=\"background:").append(headerBg).append(";text-align:center\">").append(richText(h.asText(), null)).append("</th>");
            html.append("</tr>");
        }
        for (JsonNode row : p.path("rows")) {
            html.append("<tr>");
            for (JsonNode cell : row) html.append("<td style=\"text-align:center\">").append(richText(cell.asText(), null)).append("</td>");
            html.append("</tr>");
        }
        html.append("</table>");
    }

    private void remarks(StringBuilder html, JsonNode p) {
        String label = p.path("label").asText("");
        if (!label.isBlank()) html.append("<div style=\"font-weight:bold;margin-bottom:1mm\">").append(richText(label, null)).append("</div>");
        html.append("<div class=\"").append(p.path("boxed").asBoolean(true) ? "crs-remarks-box" : "").append("\" style=\"min-height:")
                .append(PageSpec.mm(clamp(p.path("minHeightMm").asDouble(14), 0, 150))).append("\">")
                .append(valueExpr(p.path("value").asText(""))).append("</div>");
    }

    private void signatures(StringBuilder html, JsonNode p) {
        JsonNode items = p.path("items");
        if (!items.isArray() || items.isEmpty()) return;
        boolean line = p.path("line").asBoolean(false);
        html.append("<div style=\"height:").append(PageSpec.mm(clamp(p.path("gapMm").asDouble(14), 0, 80))).append("\"></div>")
                .append("<table class=\"crs-sign\"><tr>");
        int n = items.size();
        for (int i = 0; i < n; i++) {
            JsonNode it = items.get(i);
            String a = n == 1 ? align(p.path("align").asText("right")) : (i == 0 ? "left" : i == n - 1 ? "right" : "center");
            html.append("<td style=\"text-align:").append(a).append("\">");
            String img = it.path("imageData").asText("");
            String asset = it.path("imageAsset").asText("");
            if (!asset.isBlank()) html.append("<div>").append(assetImg(asset, "", "signature")).append("</div>");
            else if (img.startsWith("data:image/")) html.append("<div><img src=\"").append(Html.escape(img)).append("\" alt=\"signature\"/></div>");
            String brandKey = it.path("brandSignatory").asText("");
            if (SLUG.matcher(brandKey).matches()) {
                // A signatory from the workspace brand kit: name, title and signature stay in sync with it.
                String b = "brand.signatories." + brandKey;
                html.append("{{#if ").append(b).append(".signature}}<div><img src=\"{{").append(b).append(".signature}}\" alt=\"signature\"/></div>{{/if}}")
                        .append("<div>{{").append(b).append(".name}}</div><div").append(line ? " class=\"crs-sign-line\"" : "")
                        .append(" style=\"font-weight:bold\">{{").append(b).append(".title}}</div></td>");
                continue;
            }
            String name = it.path("name").asText("");
            if (!name.isBlank()) html.append("<div>").append(richText(name, null)).append("</div>");
            html.append("<div").append(line ? " class=\"crs-sign-line\"" : "").append(" style=\"font-weight:bold\">")
                    .append(richText(it.path("label").asText(""), null)).append("</div></td>");
        }
        html.append("</tr></table>");
    }

    private void image(StringBuilder html, JsonNode p) {
        double w = clamp(p.path("widthMm").asDouble(25), 3, 300), h = clamp(p.path("heightMm").asDouble(30), 3, 300);
        String shape = p.path("shape").asText("rect");
        String radius = "circle".equals(shape) ? "50%" : "rounded".equals(shape) ? "3mm" : "0";
        String border = p.path("borderColor").asText("");
        String style = "width:" + PageSpec.mm(w) + ";height:" + PageSpec.mm(h) + ";object-fit:cover;border-radius:" + radius
                + (border.isBlank() ? "" : ";border:" + PageSpec.num(clamp(p.path("borderWidth").asDouble(2), 0, 10)) + "px solid " + color(border, "#999999"));
        String source = p.path("source").asText("field");
        if (p.path("fullWidth").asBoolean(false)) {
            // A header/footer banner: as wide as the page, natural height (or the height given).
            style = "width:100%;display:block" + (p.has("heightMm") && p.path("heightMm").asDouble(0) > 0 ? ";height:" + PageSpec.mm(h) + ";object-fit:cover" : "");
        }
        if ("asset".equals(source)) {
            html.append(assetImg(p.path("asset").asText(""), style, ""));
        } else if ("upload".equals(source)) {
            String data = p.path("data").asText("");
            if (data.startsWith("data:image/")) html.append("<img src=\"").append(Html.escape(data)).append("\" style=\"").append(style).append("\" alt=\"\"/>");
        } else {
            String field = "logo".equals(source) ? "org.logoUrl" : path(p.path("field").asText("photo"), "photo");
            html.append("{{#if ").append(field).append("}}<img src=\"{{").append(field).append("}}\" style=\"").append(style)
                    .append("\" alt=\"\"/>{{/if}}");
        }
    }

    private void barcode(StringBuilder html, JsonNode p) {
        String field = path(p.path("field").asText("certificate.number"), "certificate.number");
        int width = (int) clamp(p.path("widthMm").asDouble(45), 10, 200);
        String align = p.path("align").asText("center");
        String margin = "left".equals(align) ? "0" : "right".equals(align) ? "0 0 0 auto" : "0 auto";
        html.append("<div style=\"width:").append(width).append("mm;margin:").append(margin).append("\">");
        html.append("{{{barcode ").append(field).append(" width=").append(width)
                .append(" height=").append((int) clamp(p.path("heightMm").asDouble(10), 3, 60))
                .append(" text=").append(p.path("showText").asBoolean(true)).append("}}}</div>");
    }

    /** QR code that opens the public verification page; printed only when verification is on. */
    private void qr(StringBuilder html, JsonNode p) {
        int size = (int) clamp(p.path("sizeMm").asDouble(24), 10, 80);
        String align = p.path("align").asText("right");
        String margin = "left".equals(align) ? "0" : "center".equals(align) ? "0 auto" : "0 0 0 auto";
        String caption = p.path("caption").asText("");
        String url = p.path("url").asText("").trim();
        if ("url".equals(p.path("target").asText("verify"))) {
            // A QR link to a fixed web address (brochures, handouts): printed whether or not verification is on.
            if (!QR_URL.matcher(url).matches()) return;
            html.append("<div style=\"width:").append(size).append("mm;margin:").append(margin)
                    .append(";text-align:center\">{{{qrCode \"").append(url).append("\" size=").append(size).append("}}}");
            if (!caption.isBlank()) html.append("<div style=\"font-size:8px;line-height:1.2\">").append(richText(caption, null)).append("</div>");
            html.append("</div>");
            return;
        }
        html.append("{{#if certificate.verifyUrl}}<div style=\"width:").append(size).append("mm;margin:").append(margin)
                .append(";text-align:center\">{{{qrCode certificate.verifyUrl size=").append(size).append("}}}");
        if (!caption.isBlank()) html.append("<div style=\"font-size:8px;line-height:1.2\">").append(richText(caption, null)).append("</div>");
        html.append("</div>{{/if}}");
    }

    private void columns(StringBuilder html, JsonNode p, int depth) {
        if (depth >= MAX_DEPTH) return;
        JsonNode cols = p.path("columns");
        if (!cols.isArray() || cols.isEmpty()) return;
        double gap = clamp(p.path("gapMm").asDouble(4), 0, 30);
        html.append("<table class=\"crs-cols\"><tr>");
        for (int i = 0; i < cols.size(); i++) {
            JsonNode c = cols.get(i);
            double w = c.path("widthPct").asDouble(100.0 / cols.size());
            html.append("<td style=\"width:").append(PageSpec.num(clamp(w, 5, 100))).append('%');
            if (i > 0) html.append(";padding-left:").append(PageSpec.mm(gap / 2));
            if (i < cols.size() - 1) html.append(";padding-right:").append(PageSpec.mm(gap / 2));
            html.append("\">");
            appendBlocks(html, c.path("blocks"), depth + 1, NO_THEME);
            html.append("</td>");
        }
        html.append("</tr></table>");
    }

    /** A full-page background picture from the image library (theme.background.asset). */
    private void appendBackground(StringBuilder html, JsonNode bg) {
        String asset = bg.path("asset").asText("");
        if (!ASSET_NAME.matcher(asset).matches()) return;
        double opacity = clamp(bg.path("opacity").asDouble(1), 0.02, 1);
        String fit = oneOf(bg.path("fit").asText("cover"), "cover", "contain", "fill") ? bg.path("fit").asText("cover") : "cover";
        html.append("{{#ifImage \"").append(asset).append("\"}}")
                .append("<div class=\"crs-background\" style=\"position:absolute;left:0;top:0;right:0;bottom:0;z-index:0;opacity:")
                .append(PageSpec.num(opacity)).append("\"><img src=\"{{img:").append(asset)
                .append("}}\" style=\"width:100%;height:100%;object-fit:").append(fit).append("\" alt=\"\"/></div>{{/ifImage}}");
    }

    /** <img> of a library image ({{img:name}}); printed only when the image exists for the school. */
    private static String assetImg(String name, String style, String alt) {
        if (!ASSET_NAME.matcher(name).matches()) return "";
        return "{{#ifImage \"" + name + "\"}}<img src=\"{{img:" + name + "}}\"" + (style.isEmpty() ? "" : " style=\"" + style + "\"")
                + " alt=\"" + alt + "\"/>{{/ifImage}}";
    }

    private void appendWatermark(StringBuilder html, JsonNode wm) {
        String type = wm.path("type").asText("none");
        if ("none".equals(type)) return;
        double size = clamp(wm.path("sizeMm").asDouble(110), 20, 250);
        double opacity = clamp(wm.path("opacity").asDouble(0.07), 0.02, 0.5);
        String style = "left:0;right:0;top:35%;opacity:" + PageSpec.num(opacity);
        if ("text".equals(type)) {
            html.append("<div class=\"crs-watermark\" style=\"").append(style).append(";font-size:").append(PageSpec.num(size / 4))
                    .append("mm;font-weight:bold;color:#000\">").append(richText(wm.path("text").asText(""), null)).append("</div>");
        } else {
            String wsrc = wm.path("source").asText("org");
            String asset = wm.path("asset").asText("");
            String src = "asset".equals(wsrc) && ASSET_NAME.matcher(asset).matches() ? "{{img:" + asset + "}}"
                    : "upload".equals(wsrc) && wm.path("data").asText("").startsWith("data:image/")
                    ? Html.escape(wm.path("data").asText()) : "{{org.logoUrl}}";
            boolean fromSchool = src.startsWith("{{");
            if (fromSchool) html.append("{{#if org.logoUrl}}");
            html.append("<div class=\"crs-watermark\" style=\"").append(style).append("\"><img src=\"").append(src)
                    .append("\" style=\"width:").append(PageSpec.mm(size)).append("\" alt=\"\"/></div>");
            if (fromSchool) html.append("{{/if}}");
        }
    }

    // ---------------------------------------------------------------- text helpers

    /**
     * Author text -> HTML: escapes everything except {{tokens}}, turns **x** into bold and newlines
     * into line breaks. When valueClass is set, each token is wrapped in a span so filled-in values
     * stand out (the bold/underlined values on certificates).
     */
    static String richText(String text, String valueClass) {
        if (text == null || text.isEmpty()) return "";
        StringBuilder out = new StringBuilder();
        Matcher m = TOKEN.matcher(text);
        int last = 0;
        while (m.find()) {
            out.append(formatStatic(text.substring(last, m.start())));
            String token = m.group();
            if (valueClass != null && !token.startsWith("{{#") && !token.startsWith("{{/") && !token.startsWith("{{else")) {
                out.append("<span class=\"").append(valueClass).append("\">").append(token).append("</span>");
            } else {
                out.append(token);
            }
            last = m.end();
        }
        out.append(formatStatic(text.substring(last)));
        // **bold** may wrap placeholders ("**{{name}}**"), so it is applied to the whole line, not per fragment.
        return BOLD.matcher(out.toString()).replaceAll("<b>$1</b>");
    }

    private static String formatStatic(String s) {
        requireNoBrokenPlaceholder(s);
        String e = Html.escape(s);
        return e.replace("\r\n", "\n").replace("\n", "<br/>");
    }

    /**
     * Text between placeholders must not hold a half-written one, such as "{{card.academicSession}"
     * or "card.academicSession}}". It would not be a placeholder, so it would be escaped and printed
     * literally on every report while the template still saved; refuse it instead.
     */
    static void requireNoBrokenPlaceholder(String s) {
        int open = s.indexOf("{{");
        if (open >= 0) {
            throw new IllegalArgumentException("Unclosed expression '" + fragment(s, open) + "' (missing '}}')");
        }
        int close = s.indexOf("}}");
        if (close >= 0) {
            int start = Math.max(0, close - 40);
            throw new IllegalArgumentException("Expression '" + s.substring(start, close + 2).strip() + "' has no opening '{{'");
        }
    }

    private static String fragment(String s, int from) {
        int end = from + 2;
        while (end < s.length() && end - from < 60 && !Character.isWhitespace(s.charAt(end)) && s.charAt(end) != '<') end++;
        return s.substring(from, end);
    }

    /** A field value: a bare path (student.name) becomes {{student.name}}; anything else is template text. */
    static String valueExpr(String v) {
        String t = v == null ? "" : v.trim();
        if (PATH.matcher(t).matches()) return "{{" + t + "}}";
        return richText(t, null);
    }

    /** Table cell: "#" is the running serial number, otherwise like valueExpr (relative to the row). */
    static String cellExpr(String v) {
        if ("#".equals(v == null ? "" : v.trim())) return "{{inc @index}}";
        return valueExpr(v);
    }

    private static String path(String v, String fallback) {
        // exams.[1].subjects (Handlebars' index notation) is the same path as exams.1.subjects
        String t = v == null ? "" : v.trim().replaceAll("\\.\\[(\\d+)]", ".$1");
        return PATH.matcher(t).matches() ? t : fallback;
    }

    static String color(String v, String fallback) {
        String t = v == null ? "" : v.trim();
        return COLOR.matcher(t).matches() ? t : fallback;
    }

    private static String fontFamily(String v) {
        String t = v == null ? "" : v.replaceAll("[^A-Za-z0-9 ,'\\-]", "").trim();
        return t.isEmpty() ? "Arial, Helvetica, sans-serif" : t;
    }

    private static String align(String v) {
        return oneOf(v, "left", "center", "right", "justify") ? v : "left";
    }

    private static String safeClass(String v) {
        return v == null ? "" : v.replaceAll("[^A-Za-z0-9_-]", "");
    }

    private static boolean oneOf(String v, String... options) {
        for (String o : options) if (o.equals(v)) return true;
        return false;
    }

    private static double clamp(double v, double min, double max) {
        return Double.isNaN(v) ? min : Math.max(min, Math.min(max, v));
    }

    private static double[] margin(JsonNode m) {
        if (m.isArray() && m.size() == 4) {
            return new double[]{clamp(m.get(0).asDouble(10), 0, 60), clamp(m.get(1).asDouble(10), 0, 60),
                    clamp(m.get(2).asDouble(10), 0, 60), clamp(m.get(3).asDouble(10), 0, 60)};
        }
        if (m.isNumber()) {
            double v = clamp(m.asDouble(), 0, 60);
            return new double[]{v, v, v, v};
        }
        return null;
    }

    /** Per-block box style chosen in the designer's "Style" panel. */
    private static String blockStyle(JsonNode s) {
        StringBuilder st = new StringBuilder();
        String align = s.path("align").asText("");
        if (!align.isEmpty()) st.append("text-align:").append(align(align)).append(';');
        double fs = s.path("fontSize").asDouble(0);
        if (fs > 0) st.append("font-size:").append(PageSpec.num(clamp(fs, 6, 60))).append("px;");
        String c = s.path("color").asText("");
        if (!c.isBlank()) st.append("color:").append(color(c, "#222222")).append(';');
        String bg = s.path("background").asText("");
        if (!bg.isBlank()) st.append("background:").append(color(bg, "transparent")).append(';');
        if (s.path("bold").asBoolean(false)) st.append("font-weight:bold;");
        if (s.path("italic").asBoolean(false)) st.append("font-style:italic;");
        if (s.path("uppercase").asBoolean(false)) st.append("text-transform:uppercase;");
        if (s.has("marginTopMm")) st.append("margin-top:").append(PageSpec.mm(clamp(s.path("marginTopMm").asDouble(0), 0, 100))).append(';');
        if (s.has("marginBottomMm")) st.append("margin-bottom:").append(PageSpec.mm(clamp(s.path("marginBottomMm").asDouble(2), 0, 100))).append(';');
        double pad = s.path("paddingMm").asDouble(0);
        if (pad > 0) st.append("padding:").append(PageSpec.mm(clamp(pad, 0, 30))).append(';');
        if (s.path("border").asBoolean(false)) {
            st.append("border:1px solid ").append(color(s.path("borderColor").asText("#999999"), "#999999")).append(';');
        }
        return st.toString();
    }
}
