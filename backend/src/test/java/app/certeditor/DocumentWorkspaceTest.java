package app.certeditor;

import app.certeditor.auth.Mailer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * The document-workspace acceptance checks, end to end through the HTTP API: branding and
 * permissions, batch issue + e-mail with per-recipient links, share-link expiry and revocation
 * (kept apart from QR verification), idempotent retries, the library, PDF tools, brochures and
 * workspace isolation. Steps share state and run in order.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:docws;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "app.storage.local-dir=build/test-files-docws",
        "app.public-url=https://docs.example.test",
        "app.mail-webhook-secret=hook-secret-123"})
@AutoConfigureMockMvc
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class DocumentWorkspaceTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired Mailer mailer;
    @Autowired JdbcTemplate jdbc;

    static Cookie admin, editor, issuer, viewer, outsider;
    static long ws, otherWs, templateId, jobId, docId, docV2Id, extractedId, brochureId, exportId;
    static long anaCert, benCert;
    static String anaLink, benLink, verifyAna;

    // ------------------------------------------------------------------ helpers

    MvcResult call(MockHttpServletRequestBuilder req, Cookie who, Object body, int expect) throws Exception {
        if (who != null) req.cookie(who);
        req.header("X-Requested-With", "test");
        if (body != null) req.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body));
        MvcResult r = mvc.perform(req).andReturn();
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(expect);
        return r;
    }

    JsonNode js(MvcResult r) throws Exception { return json.readTree(r.getResponse().getContentAsByteArray()); }

    Cookie signup(String name, String email, String invite) throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of("name", name, "email", email, "password", "correct horse 1"));
        if (invite != null) body.put("inviteToken", invite);
        return call(post("/api/auth/signup"), null, body, 200).getResponse().getCookie("ce_session");
    }

    Cookie invite(String email, String name, String role) throws Exception {
        String link = js(call(post("/api/w/" + ws + "/invitations"), admin, Map.of("email", email, "role", role), 200)).get("link").asText();
        return signup(name, email, link.replaceAll(".*/invite/", ""));
    }

    String mailTo(String to) {
        return mailer.recent().stream().filter(m -> m.to().equals(to)).findFirst().orElseThrow().body();
    }

    static String token(String body) {
        Matcher m = Pattern.compile("/s/([A-Za-z0-9_-]+)").matcher(body);
        assertThat(m.find()).as(body).isTrue();
        return m.group(1);
    }

    static String pdfText(byte[] pdf) throws Exception {
        try (PDDocument d = PDDocument.load(new ByteArrayInputStream(pdf))) { return new PDFTextStripper().getText(d); }
    }

    static int pages(byte[] pdf) throws Exception {
        try (PDDocument d = PDDocument.load(new ByteArrayInputStream(pdf))) { return d.getNumberOfPages(); }
    }

    /** A PDF with one line of text per page: "Page 1", "Page 2", ... */
    static byte[] samplePdf(int n, String prefix) throws Exception {
        try (PDDocument d = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (int i = 1; i <= n; i++) {
                PDPage p = new PDPage(PDRectangle.A4);
                d.addPage(p);
                try (PDPageContentStream cs = new PDPageContentStream(d, p)) {
                    cs.beginText();
                    cs.setFont(PDType1Font.HELVETICA, 24);
                    cs.newLineAtOffset(72, 700);
                    cs.showText(prefix + " " + i);
                    cs.endText();
                }
            }
            d.save(out);
            return out.toByteArray();
        }
    }

    JsonNode waitDeliveries(String path, int count, String... statuses) throws Exception {
        JsonNode d = null;
        for (int i = 0; i < 80; i++) {
            d = js(call(get(path), admin, null, 200));
            int done = 0;
            for (JsonNode x : d) for (String s : statuses) if (x.get("status").asText().equals(s)) done++;
            if (done >= count) return d;
            Thread.sleep(250);
        }
        throw new AssertionError("Deliveries not done: " + d);
    }

    // ------------------------------------------------------------------ 1. branding and permissions

    @Test @Order(1)
    void adminSetsBrandingAndPermissions() throws Exception {
        admin = signup("Amara Admin", "admin@acme.test", null);
        ws = js(call(post("/api/workspaces"), admin, Map.of("name", "Acme Training"), 200)).get("id").asLong();
        editor = invite("editor@acme.test", "Eli Editor", "EDITOR");
        issuer = invite("issuer@acme.test", "Ivy Issuer", "ISSUER");
        viewer = invite("viewer@acme.test", "Vic Viewer", "VIEWER");

        long sig = js(call(multipart("/api/w/" + ws + "/assets").file(new MockMultipartFile("file", "sig.png", "image/png", AcceptanceFlowTest.tinyPng()))
                .param("name", "director_sig").param("kind", "library"), admin, null, 200)).get("id").asLong();
        Map<String, Object> kit = Map.of("secondaryColor", "#aa3300", "accentColor", "#fff4e0", "fontFamily", "Georgia, serif", "tagline", "Skills that stick",
                "signatories", List.of(Map.of("key", "director", "name", "Dr. Nia Rao", "title", "Training Director", "signatureAssetId", sig)),
                "copy", List.of(Map.of("key", "about_us", "title", "About us", "text", "Acme Training has taught safety since 1998.\nISO 9001 certified.")));
        JsonNode s = js(call(put("/api/w/" + ws + "/settings"), admin, Map.of("branding", Map.of("orgName", "Acme Training", "primaryColor", "#123456"),
                "brandKit", kit), 200));
        assertThat(s.at("/brandKit/signatories/0/name").asText()).isEqualTo("Dr. Nia Rao");
        call(put("/api/w/" + ws + "/settings"), admin, Map.of("brandKit", Map.of("copy", List.of(Map.of("key", "Bad Key", "text", "x")))), 422);
        call(put("/api/w/" + ws + "/settings"), editor, Map.of("brandKit", kit), 403);

        // Permissions: the admin decides who may share. Take SHARE away from issuers, check, give it back.
        call(put("/api/w/" + ws + "/settings"), admin, Map.of("permissions", Map.of("ISSUER", List.of("VIEW", "ISSUE", "REVOKE"))), 200);
        assertThat(js(call(get("/api/w/" + ws), issuer, null, 200)).get("permissions").toString()).doesNotContain("SHARE");
        call(put("/api/w/" + ws + "/settings"), admin, Map.of("permissions", Map.of("VIEWER", List.of("VIEW", "MANAGE"))), 422);
        // Editors keep publishing; viewers stay read-only.
        call(put("/api/w/" + ws + "/settings"), admin, Map.of("permissions", Map.of("ISSUER", List.of("VIEW", "ISSUE", "SHARE", "REVOKE"))), 200);
        assertThat(js(call(get("/api/w/" + ws), issuer, null, 200)).get("permissions").toString()).contains("SHARE");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE workspace_id = ? AND action = 'permissions.update'", Integer.class, ws)).isEqualTo(2);

        // The editor builds and publishes the certificate template.
        templateId = js(call(post("/api/w/" + ws + "/templates"), editor, Map.of("starter", "participation"), 200)).get("id").asLong();
        call(post("/api/w/" + ws + "/templates/" + templateId + "/publish"), viewer, Map.of(), 403);
        call(post("/api/w/" + ws + "/templates/" + templateId + "/publish"), editor, Map.of("note", "v1"), 200);
    }

    // ------------------------------------------------------------------ 2. batch issue and e-mail

    @Test @Order(2)
    void issuerImportsIssuesAndEmailsEachRecipient() throws Exception {
        String csv = "recipientName,recipientEmail,eventName,eventDate\n"
                + "Ana Lima,ana@people.test,Fire Safety,2026-11-02\n"
                + "Ben Ito,ben@people.test,Fire Safety,2026-11-02\n";
        JsonNode parsed = js(call(multipart("/api/w/" + ws + "/files/parse").file(new MockMultipartFile("file", "people.csv", "text/csv",
                csv.getBytes(StandardCharsets.UTF_8))), issuer, null, 200));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (JsonNode r : parsed.get("rows")) {
            @SuppressWarnings("unchecked") Map<String, Object> m = json.convertValue(r, Map.class);
            m.remove("_row");
            rows.add(Map.of("values", m));
        }
        // A viewer cannot issue; an issuer without SHARE could not e-mail (checked above via permissions).
        call(post("/api/w/" + ws + "/jobs").header("Idempotency-Key", "b1"), viewer, Map.of("templateId", templateId, "rows", rows), 403);
        jobId = js(call(post("/api/w/" + ws + "/jobs").header("Idempotency-Key", "b1"), issuer,
                Map.of("templateId", templateId, "rows", rows, "sendEmail", true, "validityMonths", 12), 202)).get("id").asLong();
        for (int i = 0; i < 120; i++) {
            if (js(call(get("/api/w/" + ws + "/jobs/" + jobId), issuer, null, 200)).get("status").asText().startsWith("COMPLETED")) break;
            Thread.sleep(250);
        }
        anaCert = jdbc.queryForObject("SELECT id FROM certificates WHERE workspace_id = ? AND recipient_email = 'ana@people.test'", Long.class, ws);
        benCert = jdbc.queryForObject("SELECT id FROM certificates WHERE workspace_id = ? AND recipient_email = 'ben@people.test'", Long.class, ws);
        waitDeliveries("/api/w/" + ws + "/certificates/" + anaCert + "/deliveries", 1, "LOGGED");
        waitDeliveries("/api/w/" + ws + "/certificates/" + benCert + "/deliveries", 1, "LOGGED");

        // Each recipient got their own link, and it opens their own certificate.
        anaLink = token(mailTo("ana@people.test"));
        benLink = token(mailTo("ben@people.test"));
        assertThat(anaLink).isNotEqualTo(benLink);
        assertThat(mailTo("ana@people.test")).contains("Dear Ana Lima").contains("https://docs.example.test/v/");
        assertThat(pdfText(call(get("/api/public/share/" + anaLink + "/file"), null, null, 200).getResponse().getContentAsByteArray())).contains("Ana Lima");
        assertThat(pdfText(call(get("/api/public/share/" + benLink + "/file"), null, null, 200).getResponse().getContentAsByteArray())).contains("Ben Ito");
        JsonNode page = js(call(get("/api/public/share/" + anaLink), null, null, 200));
        assertThat(page.get("recipientName").asText()).isEqualTo("Ana Lima");
        assertThat(page.get("certificateStatus").asText()).isEqualTo("ISSUED");
        assertThat(page.toString()).doesNotContain("ana@people.test");
        verifyAna = page.get("verifyUrl").asText().replaceAll(".*/v/", "");
        // The token is not kept once the e-mail has gone out.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM deliveries WHERE workspace_id = ? AND link_token IS NOT NULL", Integer.class, ws)).isZero();
    }

    // ------------------------------------------------------------------ 3. links vs verification

    @Test @Order(3)
    void expiredOrRevokedLinksDenyAccessWhileQrShowsStatus() throws Exception {
        // A copied link with a 7-day expiry works...
        JsonNode link = js(call(post("/api/w/" + ws + "/shares"), issuer, Map.of("targetType", "CERTIFICATE", "targetId", anaCert, "expiresInDays", 7), 200));
        String t = link.get("url").asText().replaceAll(".*/s/", "");
        call(get("/api/public/share/" + t + "/file"), null, null, 200);
        call(post("/api/w/" + ws + "/shares"), viewer, Map.of("targetType", "CERTIFICATE", "targetId", anaCert), 403);
        // ...until it expires,
        jdbc.update("UPDATE share_links SET expires_at = ? WHERE id = ?", java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusDays(1)), link.get("id").asLong());
        assertThat(js(call(get("/api/public/share/" + t), null, null, 410)).get("error").asText()).isEqualTo("expired");
        call(get("/api/public/share/" + t + "/file"), null, null, 410);
        // and a revoked link is refused too, while QR verification is unaffected.
        long benLinkId = jdbc.queryForObject("SELECT share_link_id FROM deliveries WHERE certificate_id = ?", Long.class, benCert);
        call(post("/api/w/" + ws + "/shares/" + benLinkId + "/revoke"), viewer, null, 403);
        call(post("/api/w/" + ws + "/shares/" + benLinkId + "/revoke"), issuer, null, 200);
        assertThat(js(call(get("/api/public/share/" + benLink + "/file"), null, null, 410)).get("error").asText()).isEqualTo("revoked");
        String benCode = jdbc.queryForObject("SELECT verify_code FROM certificates WHERE id = ?", String.class, benCert);
        assertThat(js(call(get("/api/public/verify/" + benCode), null, null, 200)).get("status").asText()).isEqualTo("ISSUED");
        call(get("/api/public/share/not-a-real-token-xxxxxxxxxxxxxxxx"), null, null, 404);

        // Revoking the certificate: its still-active link stops serving the PDF; the QR shows REVOKED.
        call(post("/api/w/" + ws + "/certificates/" + anaCert + "/revoke"), issuer, Map.of("reason", "Wrong course"), 200);
        assertThat(js(call(get("/api/public/share/" + anaLink + "/file"), null, null, 410)).get("error").asText()).isEqualTo("certificate_revoked");
        assertThat(js(call(get("/api/public/share/" + anaLink), null, null, 200)).get("certificateStatus").asText()).isEqualTo("REVOKED");
        assertThat(js(call(get("/api/public/verify/" + verifyAna), null, null, 200)).get("status").asText()).isEqualTo("REVOKED");
        // Verification never exposes the file.
        assertThat(js(call(get("/api/public/verify/" + verifyAna), null, null, 200)).toString()).doesNotContain("/s/").doesNotContain("pdf");

        JsonNode links = js(call(get("/api/w/" + ws + "/shares?targetType=CERTIFICATE&targetId=" + anaCert), issuer, null, 200));
        assertThat(links.findValuesAsText("state")).contains("EXPIRED", "ACTIVE");
    }

    // ------------------------------------------------------------------ 4. idempotent retries

    @Test @Order(4)
    void batchRetriesNeverIssueOrSendTwice() throws Exception {
        int certs = jdbc.queryForObject("SELECT COUNT(*) FROM certificates WHERE workspace_id = ?", Integer.class, ws);
        long mails = mailer.recent().stream().filter(m -> m.to().endsWith("@people.test")).count();
        // Re-submitting the batch with the same key returns the same job and issues nothing.
        List<Map<String, Object>> rows = List.of(Map.of("values", Map.of("recipientName", "Ana Lima", "recipientEmail", "ana@people.test",
                "eventName", "Fire Safety", "eventDate", "2026-11-02")));
        assertThat(js(call(post("/api/w/" + ws + "/jobs").header("Idempotency-Key", "b1"), issuer, Map.of("templateId", templateId, "rows", rows), 200))
                .get("id").asLong()).isEqualTo(jobId);
        // Retrying a completed job's failed rows: none failed.
        call(post("/api/w/" + ws + "/jobs/" + jobId + "/retry"), issuer, null, 409);
        // "Send the batch" again: everything with an address already went out.
        call(post("/api/w/" + ws + "/jobs/" + jobId + "/send"), issuer, null, 409);
        long benDelivery = jdbc.queryForObject("SELECT id FROM deliveries WHERE certificate_id = ?", Long.class, benCert);
        call(post("/api/w/" + ws + "/deliveries/" + benDelivery + "/retry"), issuer, null, 409);   // already sent

        // A row the issuer forces back to "pending" is not issued again (idempotency key per row).
        jdbc.update("UPDATE job_items SET status = 'PENDING' WHERE job_id = ? AND row_index = 0", jobId);
        jdbc.update("UPDATE issuance_jobs SET status = 'QUEUED' WHERE id = ?", jobId);
        for (int i = 0; i < 80; i++) {
            if (js(call(get("/api/w/" + ws + "/jobs/" + jobId), issuer, null, 200)).get("status").asText().startsWith("COMPLETED")) break;
            Thread.sleep(250);
        }
        Thread.sleep(2500);   // give the mail loop a chance to (wrongly) send
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM certificates WHERE workspace_id = ?", Integer.class, ws)).isEqualTo(certs);
        assertThat(mailer.recent().stream().filter(m -> m.to().endsWith("@people.test")).count()).isEqualTo(mails);

        // A failed delivery is retried once, with its original link, and only that one.
        jdbc.update("UPDATE deliveries SET status = 'FAILED', error = 'SMTP 451 try later', link_token = 'tok-placeholder-for-test-0001' WHERE id = ?", benDelivery);
        jdbc.update("UPDATE share_links SET revoked_at = NULL WHERE id = (SELECT share_link_id FROM deliveries WHERE id = ?)", benDelivery);
        JsonNode summary = js(call(get("/api/w/" + ws + "/jobs/" + jobId), issuer, null, 200)).get("delivery");
        assertThat(summary.get("failed").asInt()).isEqualTo(1);
        call(post("/api/w/" + ws + "/deliveries/" + benDelivery + "/retry"), viewer, null, 403);
        call(post("/api/w/" + ws + "/deliveries/" + benDelivery + "/retry"), issuer, null, 200);
        call(post("/api/w/" + ws + "/deliveries/" + benDelivery + "/retry"), issuer, null, 409);   // already queued
        waitDeliveries("/api/w/" + ws + "/certificates/" + benCert + "/deliveries", 1, "LOGGED");
        assertThat(mailer.recent().stream().filter(m -> m.to().endsWith("@people.test")).count()).isEqualTo(mails + 1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM deliveries WHERE certificate_id = ?", Integer.class, benCert)).isEqualTo(1);

        // Provider confirmation is recorded apart from "submitted".
        String ref = jdbc.queryForObject("SELECT provider_ref FROM deliveries WHERE id = ?", String.class, benDelivery);
        call(post("/api/public/mail-events").header("X-Webhook-Secret", "wrong"), null, Map.of("ref", ref, "event", "delivered"), 401);
        assertThat(js(call(post("/api/public/mail-events").header("X-Webhook-Secret", "hook-secret-123"), null,
                List.of(Map.of("ref", ref, "event", "delivered"), Map.of("ref", "UNKNOWNREF123", "event", "bounced")), 200)).get("matched").asInt()).isEqualTo(1);
        JsonNode d = js(call(get("/api/w/" + ws + "/certificates/" + benCert + "/deliveries"), issuer, null, 200)).get(0);
        assertThat(d.get("status").asText()).isEqualTo("LOGGED");
        assertThat(d.get("providerStatus").asText()).isEqualTo("DELIVERED");
        assertThat(js(call(get("/api/w/" + ws + "/jobs/" + jobId), issuer, null, 200)).at("/delivery/delivered").asInt()).isEqualTo(1);
    }

    // ------------------------------------------------------------------ 5. library

    @Test @Order(5)
    void libraryHoldsApprovedVersions() throws Exception {
        MockMultipartFile pdf = new MockMultipartFile("file", "handbook.pdf", "application/pdf", samplePdf(6, "Handbook page"));
        call(multipart("/api/w/" + ws + "/documents").file(pdf).param("category", "policy"), viewer, null, 403);
        call(multipart("/api/w/" + ws + "/documents").file(new MockMultipartFile("file", "x.pdf", "application/pdf", "not a pdf at all".getBytes())),
                editor, null, 422);
        byte[] broken = samplePdf(1, "x");
        byte[] truncated = java.util.Arrays.copyOf(broken, 200);
        assertThat(js(call(multipart("/api/w/" + ws + "/documents").file(new MockMultipartFile("file", "b.pdf", "application/pdf", truncated)),
                editor, null, 422)).at("/details/file").asText()).isEqualTo("damaged");

        JsonNode d = js(call(multipart("/api/w/" + ws + "/documents").file(pdf).param("category", "policy").param("tags", "Safety, HR"), editor, null, 200));
        docId = d.get("id").asLong();
        assertThat(d.get("title").asText()).isEqualTo("handbook");
        assertThat(d.get("pageCount").asInt()).isEqualTo(6);
        assertThat(d.get("status").asText()).isEqualTo("DRAFT");
        // Not approved yet: hidden from the default (approved) library view.
        assertThat(js(call(get("/api/w/" + ws + "/library?q=handbook"), viewer, null, 200)).get("items")).isEmpty();
        call(post("/api/w/" + ws + "/documents/" + docId + "/approve"), viewer, null, 403);
        call(post("/api/w/" + ws + "/documents/" + docId + "/approve"), editor, null, 200);
        // Version 2 replaces it once approved; v1 is kept as superseded.
        docV2Id = js(call(multipart("/api/w/" + ws + "/documents").file(new MockMultipartFile("file", "handbook-2.pdf", "application/pdf",
                samplePdf(7, "Handbook v2 page"))).param("title", "handbook").param("category", "policy").param("newVersionOf", String.valueOf(docId)),
                editor, null, 200)).get("id").asLong();
        call(post("/api/w/" + ws + "/documents/" + docV2Id + "/approve"), editor, null, 200);
        JsonNode lib = js(call(get("/api/w/" + ws + "/library?q=handbook"), viewer, null, 200)).get("items");
        assertThat(lib).hasSize(1);
        assertThat(lib.get(0).get("id").asLong()).isEqualTo(docV2Id);
        assertThat(lib.get(0).get("version").asInt()).isEqualTo(2);
        JsonNode v = js(call(get("/api/w/" + ws + "/documents/" + docV2Id), viewer, null, 200)).get("versions");
        assertThat(v.findValuesAsText("status")).containsExactly("APPROVED", "SUPERSEDED");
        assertThat(js(call(get("/api/w/" + ws + "/library?category=policy&type=document"), viewer, null, 200)).get("items")).hasSize(1);
        assertThat(js(call(get("/api/w/" + ws + "/library?type=certificate"), viewer, null, 200)).get("items").get(0).get("title").asText())
                .isEqualTo("Certificate of Participation");
        // Tag search
        assertThat(js(call(get("/api/w/" + ws + "/library?q=safety"), viewer, null, 200)).get("items")).hasSize(1);
    }

    // ------------------------------------------------------------------ 7. PDF tools

    @Test @Order(6)
    void editorExtractsPagesFromAnApprovedReferenceAndKeepsTheSource() throws Exception {
        // Find the approved handbook in the library.
        JsonNode hit = js(call(get("/api/w/" + ws + "/library?q=handbook&type=document"), editor, null, 200)).get("items").get(0);
        long id = hit.get("id").asLong();
        assertThat(id).isEqualTo(docV2Id);
        String sourceSha = jdbc.queryForObject("SELECT sha256 FROM documents WHERE id = ?", String.class, id);
        byte[] before = call(get("/api/w/" + ws + "/documents/" + id + "/file"), viewer, null, 200).getResponse().getContentAsByteArray();

        // Previews
        byte[] png = call(get("/api/w/" + ws + "/documents/" + id + "/pages/1.png"), viewer, null, 200).getResponse().getContentAsByteArray();
        assertThat(png[1]).isEqualTo((byte) 'P');
        call(get("/api/w/" + ws + "/documents/" + id + "/pages/99.png"), viewer, null, 404);

        // Extract pages 2-4 into a new document.
        List<Map<String, Object>> pages = List.of(Map.of("page", 2), Map.of("page", 3), Map.of("page", 4));
        call(post("/api/w/" + ws + "/documents/" + id + "/transform"), viewer, Map.of("pages", pages, "save", true), 403);
        JsonNode ex = js(call(post("/api/w/" + ws + "/documents/" + id + "/transform"), editor,
                Map.of("pages", pages, "save", true, "title", "Handbook extract"), 200));
        extractedId = ex.get("id").asLong();
        assertThat(ex.get("pageCount").asInt()).isEqualTo(3);
        assertThat(ex.get("kind").asText()).isEqualTo("DERIVED");
        assertThat(ex.at("/source/id").asLong()).isEqualTo(id);
        assertThat(ex.get("operation").asText()).contains("Kept pages 2-4 of 7");
        String text = pdfText(call(get("/api/w/" + ws + "/documents/" + extractedId + "/file"), editor, null, 200).getResponse().getContentAsByteArray());
        assertThat(text).contains("Handbook v2 page 2").contains("Handbook v2 page 4").doesNotContain("Handbook v2 page 5");
        // The source is untouched, byte for byte.
        assertThat(jdbc.queryForObject("SELECT sha256 FROM documents WHERE id = ?", String.class, id)).isEqualTo(sourceSha);
        assertThat(call(get("/api/w/" + ws + "/documents/" + id + "/file"), viewer, null, 200).getResponse().getContentAsByteArray()).isEqualTo(before);

        // Reorder + rotate + watermark + overlays, saved as a new version of the extract.
        long logo = js(call(multipart("/api/w/" + ws + "/assets").file(new MockMultipartFile("file", "logo.png", "image/png", AcceptanceFlowTest.tinyPng()))
                .param("name", "acme_logo").param("kind", "library"), editor, null, 200)).get("id").asLong();
        Map<String, Object> body = Map.of("pages", List.of(Map.of("page", 3), Map.of("page", 1, "rotate", 90), Map.of("page", 2)),
                "watermark", Map.of("text", "INTERNAL", "opacity", 0.2),
                "overlays", List.of(Map.of("type", "text", "pages", "all", "text", "Acme Training - controlled copy", "xMm", 10, "yMm", 8, "size", 9),
                        Map.of("type", "image", "pages", "first", "assetId", logo, "xMm", 170, "yMm", 5, "widthMm", 20)),
                "save", true, "asNewVersion", true);
        JsonNode v2 = js(call(post("/api/w/" + ws + "/documents/" + extractedId + "/transform"), editor, body, 200));
        assertThat(v2.get("versionNo").asInt()).isEqualTo(2);
        assertThat(v2.get("title").asText()).isEqualTo("Handbook extract");
        byte[] out = call(get("/api/w/" + ws + "/documents/" + v2.get("id").asLong() + "/file"), editor, null, 200).getResponse().getContentAsByteArray();
        try (PDDocument d = PDDocument.load(out)) {
            assertThat(d.getNumberOfPages()).isEqualTo(3);
            assertThat(d.getPage(1).getRotation()).isEqualTo(90);
            PDFTextStripper st = new PDFTextStripper();
            st.setStartPage(1);
            st.setEndPage(1);
            String first = st.getText(d);
            assertThat(first).contains("Handbook v2 page 4").contains("controlled copy");
            assertThat(first.replaceAll("\\s", "")).contains("INTERNAL");   // diagonal text is extracted in pieces
            assertThat(d.getPage(0).getMediaBox().getWidth()).isCloseTo(PDRectangle.A4.getWidth(), org.assertj.core.data.Offset.offset(1f));
        }
        // Download without saving.
        long docs = jdbc.queryForObject("SELECT COUNT(*) FROM documents WHERE workspace_id = ?", Long.class, ws);
        byte[] dl = call(post("/api/w/" + ws + "/documents/" + id + "/transform"), editor, Map.of("pages", List.of(Map.of("page", 7))), 200)
                .getResponse().getContentAsByteArray();
        assertThat(pages(dl)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM documents WHERE workspace_id = ?", Long.class, ws)).isEqualTo(docs);

        // Clear errors.
        call(post("/api/w/" + ws + "/documents/" + id + "/transform"), editor, Map.of("pages", List.of(Map.of("page", 1), Map.of("page", 1))), 422);
        call(post("/api/w/" + ws + "/documents/" + id + "/transform"), editor, Map.of("pages", List.of(Map.of("page", 8))), 422);
        call(post("/api/w/" + ws + "/documents/" + id + "/transform"), editor, Map.of("pages", List.of(Map.of("page", 1, "rotate", 45))), 422);
        call(post("/api/w/" + ws + "/documents/" + id + "/transform"), editor, Map.of(), 422);

        // Split and merge.
        JsonNode parts = js(call(post("/api/w/" + ws + "/documents/" + id + "/split"), editor, Map.of("ranges", List.of("1-2", "3", "4-7")), 200));
        assertThat(parts).hasSize(3);
        assertThat(parts.get(2).get("pageCount").asInt()).isEqualTo(4);
        assertThat(parts.get(0).get("title").asText()).isEqualTo("handbook (pages 1-2)");
        call(post("/api/w/" + ws + "/documents/" + id + "/split"), editor, Map.of("ranges", List.of("5-9")), 422);
        JsonNode merged = js(call(post("/api/w/" + ws + "/documents/merge"), editor,
                Map.of("documentIds", List.of(parts.get(1).get("id").asLong(), extractedId), "title", "Pack", "save", true), 200));
        assertThat(merged.get("pageCount").asInt()).isEqualTo(4);
        assertThat(pdfText(call(get("/api/w/" + ws + "/documents/" + merged.get("id").asLong() + "/file"), editor, null, 200)
                .getResponse().getContentAsByteArray())).startsWith("Handbook v2 page 3");
        call(post("/api/w/" + ws + "/documents/merge"), editor, Map.of("documentIds", List.of(id)), 422);
    }

    @Test @Order(7)
    void encryptedPdfsAreRefusedWithAClearMessage() throws Exception {
        byte[] enc;
        try (PDDocument d = PDDocument.load(samplePdf(1, "Secret")); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            d.protect(new org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy("owner", "user", new org.apache.pdfbox.pdmodel.encryption.AccessPermission()));
            d.save(out);
            enc = out.toByteArray();
        }
        JsonNode e = js(call(multipart("/api/w/" + ws + "/documents").file(new MockMultipartFile("file", "secret.pdf", "application/pdf", enc)), editor, null, 422));
        assertThat(e.at("/details/file").asText()).isEqualTo("encrypted");
        assertThat(e.get("message").asText()).contains("password");
    }

    // ------------------------------------------------------------------ 8. brochures

    @Test @Order(8)
    void editorBuildsPublishesExportsAndSharesABrandedBrochure() throws Exception {
        JsonNode starters = js(call(get("/api/w/" + ws + "/templates/starters?docType=BROCHURE"), editor, null, 200));
        assertThat(starters.findValuesAsText("key")).contains("brochure-flyer", "brochure-profile", "brochure-handout", "blank")
                .doesNotContain("participation");

        // Every starter publishes and exports cleanly, on A4 with the expected page count.
        Map<String, Integer> expectedPages = Map.of("brochure-flyer", 1, "brochure-profile", 2, "brochure-handout", 2);
        for (Map.Entry<String, Integer> e : expectedPages.entrySet()) {
            long id = js(call(post("/api/w/" + ws + "/templates"), editor, Map.of("starter", e.getKey()), 200)).get("id").asLong();
            call(post("/api/w/" + ws + "/templates/" + id + "/publish"), editor, Map.of(), 200);
            long doc = js(call(post("/api/w/" + ws + "/templates/" + id + "/export"), editor, Map.of(), 200)).get("id").asLong();
            byte[] pdf = call(get("/api/w/" + ws + "/documents/" + doc + "/file"), editor, null, 200).getResponse().getContentAsByteArray();
            try (PDDocument d = PDDocument.load(pdf)) {
                assertThat(d.getNumberOfPages()).as(e.getKey()).isEqualTo(e.getValue());
                PDRectangle box = d.getPage(0).getMediaBox();
                assertThat(box.getWidth()).as(e.getKey()).isCloseTo(PDRectangle.A4.getWidth(), org.assertj.core.data.Offset.offset(2f));
                assertThat(box.getHeight()).as(e.getKey()).isCloseTo(PDRectangle.A4.getHeight(), org.assertj.core.data.Offset.offset(2f));
            }
        }

        // The editor creates a flyer, edits the content (the starter is not changed), uses the brand kit.
        JsonNode t = js(call(post("/api/w/" + ws + "/templates"), editor, Map.of("starter", "brochure-flyer", "name", "Spring workshop flyer"), 200));
        brochureId = t.get("id").asLong();
        assertThat(t.get("docType").asText()).isEqualTo("BROCHURE");
        com.fasterxml.jackson.databind.node.ObjectNode design = (com.fasterxml.jackson.databind.node.ObjectNode) t.get("design");
        com.fasterxml.jackson.databind.node.ArrayNode blocks = (com.fasterxml.jackson.databind.node.ArrayNode) design.at("/pages/0/blocks");
        ((com.fasterxml.jackson.databind.node.ObjectNode) blocks.get(1).get("props")).put("text", "Spring Safety Week");
        // A signature block bound to the brand kit's director.
        blocks.add(json.readTree("{\"id\":\"sig1\",\"type\":\"signatures\",\"hidden\":false,\"showIf\":\"\",\"style\":{},"
                + "\"props\":{\"gapMm\":4,\"line\":false,\"align\":\"left\",\"items\":[{\"label\":\"x\",\"brandSignatory\":\"director\"}]}}"));
        ((com.fasterxml.jackson.databind.node.ObjectNode) design.get("theme")).put("primaryColor", "#123456");
        com.fasterxml.jackson.databind.node.ObjectNode draft = json.createObjectNode();
        draft.set("design", design);
        draft.set("fields", t.get("fields"));
        draft.set("testData", t.get("testData"));
        draft.put("category", "event");
        draft.put("revision", t.get("revision").asInt());
        call(put("/api/w/" + ws + "/templates/" + brochureId), viewer, draft, 403);
        assertThat(js(call(put("/api/w/" + ws + "/templates/" + brochureId), editor, draft, 200)).get("problems")).isEmpty();

        // Draft preview, then publish; exports need a published version.
        String preview = call(post("/api/w/" + ws + "/templates/" + brochureId + "/preview"), editor,
                Map.of("editorMode", "DESIGNER", "design", design, "fields", t.get("fields"), "values", Map.of()), 200).getResponse().getContentAsString();
        assertThat(preview).contains("Spring Safety Week").contains("Acme Training has taught safety since 1998.<br/>ISO 9001 certified.".replace("<br/>", "<br>"));
        assertThat(js(call(post("/api/w/" + ws + "/templates/" + brochureId + "/export"), editor, Map.of(), 409)).get("message").asText()).contains("Publish this brochure");
        call(post("/api/w/" + ws + "/templates/" + brochureId + "/publish"), viewer, Map.of(), 403);
        JsonNode pub = js(call(post("/api/w/" + ws + "/templates/" + brochureId + "/publish"), editor, Map.of("note", "Spring edition"), 200));
        assertThat(pub.get("publishedVersion").asInt()).isEqualTo(1);
        // Brochures are not issued.
        call(post("/api/w/" + ws + "/certificates"), issuer, Map.of("templateId", brochureId, "values", Map.of()), 409);
        assertThat(js(call(get("/api/w/" + ws + "/templates"), issuer, null, 200)).findValuesAsText("name")).doesNotContain("Spring workshop flyer");
        assertThat(js(call(get("/api/w/" + ws + "/templates?docType=BROCHURE"), issuer, null, 200)).findValuesAsText("name")).contains("Spring workshop flyer");

        // References: a web page and a private library document.
        call(post("/api/w/" + ws + "/links"), editor, Map.of("ownerType", "TEMPLATE", "ownerId", brochureId, "label", "Course page", "url", "https://acme.test/spring"), 200);
        call(post("/api/w/" + ws + "/links"), editor, Map.of("ownerType", "TEMPLATE", "ownerId", brochureId, "label", "Safety handbook", "documentId", docV2Id), 200);
        call(post("/api/w/" + ws + "/links"), editor, Map.of("ownerType", "TEMPLATE", "ownerId", brochureId, "label", "Bad", "url", "javascript:alert(1)"), 422);
        call(post("/api/w/" + ws + "/links"), viewer, Map.of("ownerType", "TEMPLATE", "ownerId", brochureId, "label", "x", "url", "https://x.test"), 403);

        // Export the published version to the library, then share it with one recipient.
        call(post("/api/w/" + ws + "/templates/" + brochureId + "/export"), viewer, Map.of(), 403);
        JsonNode exp = js(call(post("/api/w/" + ws + "/templates/" + brochureId + "/export"), editor, Map.of(), 200));
        exportId = exp.get("id").asLong();
        assertThat(exp.get("kind").asText()).isEqualTo("EXPORT");
        assertThat(exp.get("title").asText()).isEqualTo("Spring workshop flyer v1");
        byte[] pdf = call(get("/api/w/" + ws + "/documents/" + exportId + "/file"), editor, null, 200).getResponse().getContentAsByteArray();
        String text = pdfText(pdf);
        assertThat(text).contains("Spring Safety Week").contains("Acme Training").contains("Skills that stick").contains("Dr. Nia Rao")
                .contains("Training Director").doesNotContain("PREVIEW");
        assertThat(pages(pdf)).isEqualTo(1);

        call(post("/api/w/" + ws + "/documents/" + exportId + "/send"), viewer, Map.of("email", "client@partner.test"), 403);
        call(post("/api/w/" + ws + "/documents/" + exportId + "/send"), editor, Map.of("email", "client@partner.test", "name", "Priya",
                "note", "Here is our spring flyer.", "expiresInDays", 14), 200);
        waitDeliveries("/api/w/" + ws + "/documents/" + exportId + "/deliveries", 1, "LOGGED");
        String mail = mailTo("client@partner.test");
        assertThat(mail).contains("Hello Priya").contains("Here is our spring flyer.").contains("Spring workshop flyer v1").contains("works until");
        String tok = token(mail);
        JsonNode page = js(call(get("/api/public/share/" + tok), null, null, 200));
        assertThat(page.get("title").asText()).isEqualTo("Spring workshop flyer v1");
        assertThat(page.get("references").findValuesAsText("label")).contains("Course page", "Safety handbook");
        assertThat(page.get("references").toString()).contains("https://acme.test/spring").contains("\"internal\":true").doesNotContain("handbook.pdf");
        assertThat(pages(call(get("/api/public/share/" + tok + "/file"), null, null, 200).getResponse().getContentAsByteArray())).isEqualTo(1);
        // The private reference still needs workspace access.
        call(get("/api/w/" + ws + "/documents/" + docV2Id), null, null, 401);

        // A new published version and export leave the earlier export (and its share link) untouched.
        draft.put("revision", pub.get("revision").asInt());
        ((com.fasterxml.jackson.databind.node.ObjectNode) blocks.get(1).get("props")).put("text", "Summer Safety Week");
        call(put("/api/w/" + ws + "/templates/" + brochureId), editor, draft, 200);
        call(post("/api/w/" + ws + "/templates/" + brochureId + "/publish"), editor, Map.of(), 200);
        long exp2 = js(call(post("/api/w/" + ws + "/templates/" + brochureId + "/export"), editor, Map.of(), 200)).get("id").asLong();
        assertThat(pdfText(call(get("/api/w/" + ws + "/documents/" + exp2 + "/file"), editor, null, 200).getResponse().getContentAsByteArray())).contains("Summer Safety Week");
        assertThat(pdfText(call(get("/api/public/share/" + tok + "/file"), null, null, 200).getResponse().getContentAsByteArray())).contains("Spring Safety Week");
        // Archiving the export withdraws access through its links.
        call(post("/api/w/" + ws + "/documents/" + exportId + "/archive"), editor, Map.of("archived", true), 200);
        call(get("/api/public/share/" + tok + "/file"), null, null, 410);
    }

    // ------------------------------------------------------------------ 6. isolation

    @Test @Order(20)
    void otherWorkspacesSeeNothing() throws Exception {
        outsider = signup("Oscar Outsider", "oscar@rival.test", null);
        otherWs = js(call(post("/api/workspaces"), outsider, Map.of("name", "Rival Ltd"), 200)).get("id").asLong();
        String w = "/api/w/" + ws;
        call(get(w + "/library"), outsider, null, 404);
        call(get(w + "/documents/" + docId), outsider, null, 404);
        call(get(w + "/documents/" + docId + "/file"), outsider, null, 404);
        call(get(w + "/documents/" + docId + "/deliveries"), outsider, null, 404);
        call(get(w + "/certificates/" + benCert + "/deliveries"), outsider, null, 404);
        call(get(w + "/shares?targetType=CERTIFICATE&targetId=" + benCert), outsider, null, 404);
        call(post(w + "/shares"), outsider, Map.of("targetType", "DOCUMENT", "targetId", docId), 404);
        // Their own workspace id with our ids: not found, never someone else's data.
        String o = "/api/w/" + otherWs;
        call(get(o + "/documents/" + docId), outsider, null, 404);
        call(get(o + "/documents/" + docId + "/file"), outsider, null, 404);
        call(get(o + "/certificates/" + benCert + "/deliveries"), outsider, null, 404);
        call(post(o + "/shares"), outsider, Map.of("targetType", "DOCUMENT", "targetId", docId), 404);
        call(post(o + "/documents/" + docId + "/send"), outsider, Map.of("email", "x@rival.test"), 404);
        call(get(o + "/links?ownerType=DOCUMENT&ownerId=" + docId), outsider, null, 404);
        long ourLink = jdbc.queryForObject("SELECT MAX(id) FROM share_links WHERE workspace_id = ?", Long.class, ws);
        call(post(o + "/shares/" + ourLink + "/revoke"), outsider, null, 404);
        long ourDelivery = jdbc.queryForObject("SELECT MAX(id) FROM deliveries WHERE workspace_id = ?", Long.class, ws);
        call(post(o + "/deliveries/" + ourDelivery + "/retry"), outsider, null, 404);
        assertThat(js(call(get(o + "/library?approved=false"), outsider, null, 200)).get("items")).isEmpty();
        call(post(o + "/documents/" + docId + "/transform"), outsider, Map.of("pages", List.of(Map.of("page", 1))), 404);
        call(delete(o + "/links/1"), outsider, null, 404);
    }
}
