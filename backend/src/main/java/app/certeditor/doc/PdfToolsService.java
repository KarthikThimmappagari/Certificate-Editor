package app.certeditor.doc;

import app.certeditor.asset.AssetService;
import app.certeditor.common.ApiException;
import org.apache.pdfbox.multipdf.PDFMergerUtility;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.util.Matrix;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Page-level PDF tools on library documents: reorder, rotate, remove, extract, split, merge,
 * and stamp watermarks or text/image overlays on top of the existing content. Every operation
 * reads the stored file and writes a new one, so originals (and issued certificates, which these
 * tools never touch) are never modified.
 *
 * <p>Deliberately out of scope: OCR, editing text inside a PDF, digital signatures and permanent
 * redaction. Overlays are drawn on top of the page; they do not remove what is underneath.
 */
@Service
public class PdfToolsService {
    private static final float MM = 72f / 25.4f;
    private static final Pattern COLOR = Pattern.compile("^#[0-9a-fA-F]{6}$");
    private static final Pattern RANGE = Pattern.compile("^\\s*(\\d{1,4})\\s*(?:-\\s*(\\d{1,4})\\s*)?$");
    private static final List<String> UNICODE_FONTS = List.of("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
            "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", "/Library/Fonts/Arial Unicode.ttf", "/System/Library/Fonts/Supplemental/Arial Unicode.ttf");

    public record PageRef(Integer page, Integer rotate) { }

    public record Watermark(String text, Double opacity, Double size, String color, Double angle) { }

    /** A text or image placed on pages; position from the top-left of the page as it is displayed, in mm. */
    public record Overlay(String type, String pages, String text, Long assetId, Double xMm, Double yMm, Double widthMm, Double size,
                          String color, Double opacity) { }

    public record TransformRequest(List<PageRef> pages, Watermark watermark, List<Overlay> overlays, String title, Boolean save,
                                   Boolean asNewVersion) { }

    public record Result(byte[] bytes, String operation) { }

    private final DocumentService documents;
    private final AssetService assets;

    public PdfToolsService(DocumentService documents, AssetService assets) {
        this.documents = documents;
        this.assets = assets;
    }

    // ------------------------------------------------------------------ transform

    /** Applies page selection/order/rotation, then watermark and overlays. Returns the new PDF. */
    public Result transform(long ws, long docId, TransformRequest r) {
        PDDocument doc = PdfSupport.open(documents.bytes(ws, docId), documents.maxPages());
        try {
            List<String> ops = new ArrayList<>();
            List<PDPage> original = new ArrayList<>();
            doc.getPages().forEach(original::add);
            int n = original.size();
            if (r.pages() != null) {
                if (r.pages().isEmpty()) throw ApiException.invalid("Keep at least one page.", Map.of("pages", "empty"));
                Set<Integer> seen = new HashSet<>();
                List<PDPage> order = new ArrayList<>();
                List<Integer> rotations = new ArrayList<>();
                for (PageRef p : r.pages()) {
                    if (p.page() == null || p.page() < 1 || p.page() > n) throw ApiException.invalid("Page " + p.page() + " does not exist (1-" + n + ").", Map.of("pages", "range"));
                    if (!seen.add(p.page())) throw ApiException.invalid("Page " + p.page() + " is listed twice.", Map.of("pages", "duplicate"));
                    int rot = p.rotate() == null ? 0 : p.rotate();
                    if (rot % 90 != 0) throw ApiException.invalid("Rotate pages by 90, 180 or 270 degrees.", Map.of("pages", "rotation"));
                    order.add(original.get(p.page() - 1));
                    rotations.add(((rot % 360) + 360) % 360);
                }
                for (PDPage p : original) doc.removePage(p);
                for (int i = 0; i < order.size(); i++) {
                    PDPage p = order.get(i);
                    if (rotations.get(i) != 0) p.setRotation((p.getRotation() + rotations.get(i)) % 360);
                    doc.addPage(p);
                }
                List<Integer> kept = r.pages().stream().map(PageRef::page).toList();
                boolean reordered = !kept.equals(kept.stream().sorted().toList());
                if (kept.size() < n) ops.add("kept pages " + ranges(kept) + " of " + n);
                if (reordered) ops.add("reordered");
                long rotated = rotations.stream().filter(x -> x != 0).count();
                if (rotated > 0) ops.add("rotated " + rotated + " page(s)");
            }
            if (r.watermark() != null && r.watermark().text() != null && !r.watermark().text().isBlank()) {
                watermark(doc, r.watermark());
                ops.add("watermark \"" + r.watermark().text().trim() + "\"");
            }
            if (r.overlays() != null && !r.overlays().isEmpty()) {
                if (r.overlays().size() > 20) throw ApiException.invalid("Up to 20 overlays at a time.", Map.of("overlays", "too_many"));
                for (Overlay o : r.overlays()) overlay(ws, doc, o);
                ops.add(r.overlays().size() + " overlay(s)");
            }
            if (ops.isEmpty()) throw ApiException.invalid("Nothing to change: choose pages, a watermark or an overlay.", Map.of("pages", "none"));
            return new Result(save(doc), capitalise(String.join("; ", ops)));
        } finally {
            PdfSupport.close(doc);
        }
    }

    /** Splits into one document per range, e.g. ["1-3", "4", "5-9"]. */
    public List<Result> split(long ws, long docId, List<String> ranges) {
        if (ranges == null || ranges.isEmpty() || ranges.size() > 50) throw ApiException.invalid("Give 1-50 page ranges, such as 1-3.", Map.of("ranges", "invalid"));
        int n = documents.row(ws, docId).get("page_count") instanceof Number c ? c.intValue() : 0;
        List<Result> out = new ArrayList<>();
        for (String range : ranges) {
            List<Integer> pages = parseRange(range, n);
            List<PageRef> refs = pages.stream().map(p -> new PageRef(p, 0)).toList();
            byte[] bytes = transform(ws, docId, new TransformRequest(refs, null, null, null, false, false)).bytes();
            out.add(new Result(bytes, "Pages " + ranges(pages)));
        }
        return out;
    }

    /** Joins documents in the given order (2-20 documents, total pages within the limit). */
    public Result merge(long ws, List<Long> ids) {
        if (ids == null || ids.size() < 2 || ids.size() > 20) throw ApiException.invalid("Choose 2 to 20 documents to merge.", Map.of("documentIds", "count"));
        int total = 0;
        for (Long id : ids) total += ((Number) documents.row(ws, id).get("page_count")).intValue();
        if (total > documents.maxPages()) throw ApiException.invalid("The merged PDF would have " + total + " pages; the limit is " + documents.maxPages() + ".", Map.of("documentIds", "too_many_pages"));
        PDDocument out = new PDDocument();
        List<PDDocument> open = new ArrayList<>();
        try {
            PDFMergerUtility m = new PDFMergerUtility();
            for (Long id : ids) {
                PDDocument d = PdfSupport.open(documents.bytes(ws, id), documents.maxPages());
                open.add(d);
                m.appendDocument(out, d);
            }
            return new Result(save(out), "Merged " + ids.size() + " documents (" + total + " pages)");
        } catch (IOException e) {
            throw ApiException.invalid("These PDFs could not be merged: " + e.getMessage(), Map.of("documentIds", "merge_failed"));
        } finally {
            open.forEach(PdfSupport::close);
            PdfSupport.close(out);
        }
    }

    // ------------------------------------------------------------------ previews

    /** One page as a PNG for the page grid (about 100 dpi at scale 1). */
    public byte[] pageImage(long ws, long docId, int page, double scale) {
        PDDocument doc = PdfSupport.open(documents.bytes(ws, docId), documents.maxPages());
        try {
            if (page < 1 || page > doc.getNumberOfPages()) throw ApiException.notFound("Page " + page);
            float dpi = (float) (Math.max(0.3, Math.min(scale, 2.0)) * 100);
            BufferedImage img = new PDFRenderer(doc).renderImageWithDPI(page - 1, dpi, ImageType.RGB);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(img, "png", out);
            return out.toByteArray();
        } catch (IOException e) {
            throw ApiException.invalid("This page could not be rendered for preview. The PDF itself is unchanged.", Map.of("page", "render_failed"));
        } finally {
            PdfSupport.close(doc);
        }
    }

    // ------------------------------------------------------------------ drawing

    /** A content stream drawing in "visual" coordinates: origin bottom-left of the page as displayed (rotation applied). */
    private record Canvas(PDPageContentStream cs, float width, float height) { }

    private Canvas canvas(PDDocument doc, PDPage page) throws IOException {
        PDPageContentStream cs = new PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true);
        PDRectangle box = page.getCropBox();
        float w = box.getWidth(), h = box.getHeight(), x0 = box.getLowerLeftX(), y0 = box.getLowerLeftY();
        int rot = ((page.getRotation() % 360) + 360) % 360;
        switch (rot) {
            case 90 -> cs.transform(new Matrix(0, 1, -1, 0, x0 + w, y0));
            case 180 -> cs.transform(new Matrix(-1, 0, 0, -1, x0 + w, y0 + h));
            case 270 -> cs.transform(new Matrix(0, -1, 1, 0, x0, y0 + h));
            default -> cs.transform(Matrix.getTranslateInstance(x0, y0));
        }
        boolean swap = rot == 90 || rot == 270;
        return new Canvas(cs, swap ? h : w, swap ? w : h);
    }

    private void watermark(PDDocument doc, Watermark w) {
        String text = w.text().trim();
        if (text.length() > 60) throw ApiException.invalid("Keep the watermark to 60 characters.", Map.of("watermark", "too_long"));
        float opacity = (float) clamp(w.opacity(), 0.05, 0.6, 0.15);
        float angle = (float) clamp(w.angle(), -90, 90, 45);
        Color color = color(w.color(), "#888888");
        PDFont font = font(doc, text, true);
        try {
            for (PDPage page : doc.getPages()) {
                Canvas c = canvas(doc, page);
                try (PDPageContentStream cs = c.cs()) {
                    float size = w.size() == null ? Math.min(c.width(), c.height()) / Math.max(4, text.length()) * 1.6f : (float) clamp(w.size(), 8, 200, 60);
                    float tw = font.getStringWidth(text) / 1000 * size;
                    alpha(cs, opacity);
                    cs.setNonStrokingColor(color);
                    cs.beginText();
                    cs.setFont(font, size);
                    Matrix m = Matrix.getRotateInstance(Math.toRadians(angle), c.width() / 2, c.height() / 2);
                    m.translate(-tw / 2, -size / 3);
                    cs.setTextMatrix(m);
                    cs.showText(text);
                    cs.endText();
                }
            }
        } catch (IOException e) {
            throw ApiException.invalid("The watermark could not be added to this PDF.", Map.of("watermark", "failed"));
        }
    }

    private void overlay(long ws, PDDocument doc, Overlay o) {
        int n = doc.getNumberOfPages();
        Set<Integer> targets = pageSet(o.pages(), n);
        float x = (float) clamp(o.xMm(), 0, 2000, 10) * MM;
        float y = (float) clamp(o.yMm(), 0, 2000, 10) * MM;
        float opacity = (float) clamp(o.opacity(), 0.05, 1, 1);
        try {
            if ("image".equals(o.type())) {
                if (o.assetId() == null) throw ApiException.invalid("Choose an image for the overlay.", Map.of("overlays", "image"));
                AssetService.Content img = assets.content(ws, o.assetId());
                if (!img.contentType().equals("image/png") && !img.contentType().equals("image/jpeg")) {
                    throw ApiException.invalid("Image overlays must be PNG or JPEG.", Map.of("overlays", "image_type"));
                }
                PDImageXObject x0 = PDImageXObject.createFromByteArray(doc, img.bytes(), "overlay");
                float w = (float) clamp(o.widthMm(), 3, 500, 40) * MM;
                float h = w * x0.getHeight() / Math.max(1, x0.getWidth());
                for (int i : targets) {
                    Canvas c = canvas(doc, doc.getPage(i - 1));
                    try (PDPageContentStream cs = c.cs()) {
                        alpha(cs, opacity);
                        cs.drawImage(x0, x, c.height() - y - h, w, h);
                    }
                }
            } else if ("text".equals(o.type())) {
                String text = o.text() == null ? "" : o.text().replaceAll("[\\r\\n\\t]+", " ").trim();
                if (text.isEmpty() || text.length() > 200) throw ApiException.invalid("Overlay text must be 1-200 characters.", Map.of("overlays", "text"));
                float size = (float) clamp(o.size(), 6, 96, 12);
                PDFont font = font(doc, text, false);
                Color color = color(o.color(), "#000000");
                for (int i : targets) {
                    Canvas c = canvas(doc, doc.getPage(i - 1));
                    try (PDPageContentStream cs = c.cs()) {
                        alpha(cs, opacity);
                        cs.setNonStrokingColor(color);
                        cs.beginText();
                        cs.setFont(font, size);
                        cs.newLineAtOffset(x, c.height() - y - size);
                        cs.showText(text);
                        cs.endText();
                    }
                }
            } else {
                throw ApiException.invalid("Overlay type must be text or image.", Map.of("overlays", "type"));
            }
        } catch (IOException e) {
            throw ApiException.invalid("The overlay could not be added to this PDF.", Map.of("overlays", "failed"));
        }
    }

    private static void alpha(PDPageContentStream cs, float opacity) throws IOException {
        PDExtendedGraphicsState gs = new PDExtendedGraphicsState();
        gs.setNonStrokingAlphaConstant(opacity);
        gs.setStrokingAlphaConstant(opacity);
        cs.setGraphicsStateParameters(gs);
    }

    /** Helvetica for Latin text; a Unicode font (if installed) for anything else. */
    private static PDFont font(PDDocument doc, String text, boolean bold) {
        PDFont latin = bold ? PDType1Font.HELVETICA_BOLD : PDType1Font.HELVETICA;
        try {
            latin.encode(text);
            return latin;
        } catch (IllegalArgumentException | IOException notLatin) {
            for (String path : UNICODE_FONTS) {
                File f = new File(path);
                if (!f.isFile()) continue;
                try {
                    PDType0Font u = PDType0Font.load(doc, f);
                    u.encode(text);
                    return u;
                } catch (IllegalArgumentException | IOException ignored) { /* try the next font */ }
            }
            throw ApiException.invalid("This text uses characters the PDF fonts available here cannot draw. Use Latin letters, digits and punctuation.",
                    Map.of("overlays", "characters"));
        }
    }

    private byte[] save(PDDocument doc) {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            doc.save(out);
            byte[] b = out.toByteArray();
            if (b.length > documents.maxBytes()) throw ApiException.invalid("The result would be larger than " + documents.maxBytes() / 1024 / 1024 + " MB.", Map.of("file", "too_large"));
            return b;
        } catch (IOException e) {
            throw ApiException.invalid("The PDF could not be written: " + e.getMessage(), Map.of("file", "write_failed"));
        }
    }

    // ------------------------------------------------------------------ parsing helpers

    static List<Integer> parseRange(String range, int n) {
        var m = RANGE.matcher(range == null ? "" : range);
        if (!m.matches()) throw ApiException.invalid("'" + range + "' is not a page range like 2-5.", Map.of("ranges", "invalid"));
        int a = Integer.parseInt(m.group(1)), b = m.group(2) == null ? a : Integer.parseInt(m.group(2));
        if (a < 1 || b > n || a > b) throw ApiException.invalid("Range " + range.trim() + " is outside pages 1-" + n + ".", Map.of("ranges", "range"));
        List<Integer> out = new ArrayList<>();
        for (int i = a; i <= b; i++) out.add(i);
        return out;
    }

    /** "all", "first", "last", or a list like "1,3-4". */
    static Set<Integer> pageSet(String spec, int n) {
        String s = spec == null || spec.isBlank() ? "all" : spec.trim().toLowerCase();
        Set<Integer> out = new TreeSet<>();
        switch (s) {
            case "all" -> { for (int i = 1; i <= n; i++) out.add(i); }
            case "first" -> out.add(1);
            case "last" -> out.add(n);
            default -> { for (String part : s.split(",")) out.addAll(parseRange(part, n)); }
        }
        return out;
    }

    /** 1,2,3,5 → "1-3, 5". */
    static String ranges(List<Integer> pages) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < pages.size(); i++) {
            int start = pages.get(i), end = start;
            while (i + 1 < pages.size() && pages.get(i + 1) == end + 1) end = pages.get(++i);
            if (b.length() > 0) b.append(", ");
            b.append(start == end ? String.valueOf(start) : start + "-" + end);
        }
        return b.toString();
    }

    private static double clamp(Double v, double min, double max, double dflt) {
        double d = v == null || v.isNaN() ? dflt : v;
        return Math.max(min, Math.min(max, d));
    }

    private static Color color(String hex, String dflt) {
        String h = hex != null && COLOR.matcher(hex).matches() ? hex : dflt;
        return Color.decode(h);
    }

    private static String capitalise(String s) { return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1); }

    /** For callers that save results: the new document's title. */
    static String title(String base, String requested, String suffix) {
        if (requested != null && !requested.isBlank()) return requested.trim();
        String t = base + " (" + suffix + ")";
        return t.length() > 200 ? t.substring(0, 200) : t;
    }
}
