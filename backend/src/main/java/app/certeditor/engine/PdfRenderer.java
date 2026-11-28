package app.certeditor.engine;

import com.openhtmltopdf.pdfboxout.PdfRendererBuilder;
import com.openhtmltopdf.svgsupport.BatikSVGDrawer;
import org.jsoup.helper.W3CDom;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;

/**
 * HTML -> PDF with openhtmltopdf. It implements CSS 2.1 paged media (no flexbox/grid), which is
 * why the designer lays everything out with tables.
 *
 * Resources are taken only from data: URIs (logos, photos and library images are all inlined
 * before rendering). An open resolver would let a template make this server request arbitrary URLs.
 */
@Component
public class PdfRenderer {

    public byte[] toPdf(String html) throws IOException {
        org.w3c.dom.Document w3c = new W3CDom().fromJsoup(DocumentAssembler.parse(html));
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PdfRendererBuilder builder = new PdfRendererBuilder();
            builder.useFastMode();
            builder.useSVGDrawer(new BatikSVGDrawer());
            builder.useUriResolver((base, uri) -> isAllowed(uri) ? uri : null);
            builder.withW3cDocument(w3c, null);
            builder.toStream(out);
            builder.run();
            return out.toByteArray();
        }
    }

    boolean isAllowed(String uri) {
        return uri != null && uri.startsWith("data:image/");
    }
}
