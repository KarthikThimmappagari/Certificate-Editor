package app.certeditor.doc;

import app.certeditor.common.ApiException;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;

import java.io.IOException;
import java.util.Map;

/** Server-side checks for uploaded PDFs, with errors a person can act on. */
public final class PdfSupport {
    private PdfSupport() { }

    /** True when the bytes start like a PDF (the header may follow a little junk, as readers allow). */
    public static boolean looksLikePdf(byte[] b) {
        if (b == null || b.length < 8) return false;
        int limit = Math.min(b.length - 5, 1024);
        for (int i = 0; i <= limit; i++) {
            if (b[i] == '%' && b[i + 1] == 'P' && b[i + 2] == 'D' && b[i + 3] == 'F' && b[i + 4] == '-') return true;
        }
        return false;
    }

    /** Opens a PDF for reading, or explains why it cannot be used. The caller closes it. */
    public static PDDocument open(byte[] bytes, int maxPages) {
        if (!looksLikePdf(bytes)) throw ApiException.invalid("This file is not a PDF. Upload a .pdf file.", Map.of("file", "not_pdf"));
        PDDocument doc;
        try {
            doc = PDDocument.load(bytes);
        } catch (InvalidPasswordException e) {
            throw ApiException.invalid("This PDF is password-protected. Remove the password (e.g. print to a new PDF) and upload it again.",
                    Map.of("file", "encrypted"));
        } catch (IOException e) {
            throw ApiException.invalid("This PDF is damaged or uses features we cannot read. Re-export it from the original program and try again.",
                    Map.of("file", "damaged"));
        }
        try {
            if (doc.isEncrypted()) {
                throw ApiException.invalid("This PDF has editing restrictions (encryption). Save an unrestricted copy and upload that.",
                        Map.of("file", "encrypted"));
            }
            int pages = doc.getNumberOfPages();
            if (pages == 0) {
                // Truncated or broken files often parse leniently as "no pages".
                throw ApiException.invalid("This PDF has no readable pages; it may be damaged or incomplete. Re-export it and try again.",
                        Map.of("file", "damaged"));
            }
            if (pages > maxPages) throw ApiException.invalid("This PDF has " + pages + " pages; the limit is " + maxPages + ".", Map.of("file", "too_many_pages"));
            return doc;
        } catch (RuntimeException e) {
            close(doc);
            throw e;
        }
    }

    public static int pageCount(byte[] bytes, int maxPages) {
        PDDocument d = open(bytes, maxPages);
        try { return d.getNumberOfPages(); } finally { close(d); }
    }

    public static void close(PDDocument d) {
        try { if (d != null) d.close(); } catch (IOException ignored) { }
    }
}
