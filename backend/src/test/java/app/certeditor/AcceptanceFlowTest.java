package app.certeditor;

import app.certeditor.auth.Mailer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.Cookie;
import org.apache.pdfbox.pdmodel.PDDocument;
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
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * The product's acceptance criteria, end to end through the HTTP API on a real database, real
 * file storage and the real PDF renderer. Steps share state and run in order.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:accept;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "app.storage.local-dir=build/test-files",
        "app.public-url=https://certs.example.test"})
@AutoConfigureMockMvc
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AcceptanceFlowTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired Mailer mailer;
    @Autowired JdbcTemplate jdbc;

    static Cookie owner, editor, issuer, otherOwner;
    static long ws, otherWs, templateId, certId, jobId;
    static String verifyCode, certNo, issuerKey;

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
        Map<String, Object> body = new java.util.HashMap<>(Map.of("name", name, "email", email, "password", "correct horse 1"));
        if (invite != null) body.put("inviteToken", invite);
        return call(post("/api/auth/signup"), null, body, 200).getResponse().getCookie("ce_session");
    }

    String lastLink(String to, String path) {
        String body = mailer.recent().stream().filter(m -> m.to().equals(to)).findFirst().orElseThrow().body();
        Matcher m = Pattern.compile(Pattern.quote(path) + "([A-Za-z0-9_\\-]+)").matcher(body);
        assertThat(m.find()).isTrue();
        return m.group(1);
    }

    static String pdfText(byte[] pdf) throws Exception {
        try (PDDocument d = PDDocument.load(new ByteArrayInputStream(pdf))) { return new PDFTextStripper().getText(d); }
    }

    // ------------------------------------------------------------------ 1. login and workspace

    @Test @Order(1)
    void ownerSignsUpCreatesWorkspaceAndInvites() throws Exception {
        owner = signup("Olivia Owner", "owner@example.com", null);
        JsonNode created = js(call(post("/api/workspaces"), owner, Map.of("name", "Riverside Academy"), 200));
        ws = created.get("id").asLong();
        assertThat(created.get("role").asText()).isEqualTo("OWNER");

        call(put("/api/w/" + ws + "/settings"), owner, Map.of("branding", Map.of("orgName", "Riverside Academy", "address", "12 River Road")), 200);

        JsonNode inv = js(call(post("/api/w/" + ws + "/invitations"), owner, Map.of("email", "editor@example.com", "role", "EDITOR"), 200));
        assertThat(inv.get("link").asText()).startsWith("https://certs.example.test/invite/");
        String token = lastLink("editor@example.com", "/invite/");
        assertThat(js(call(get("/api/invitations/" + token), null, null, 200)).get("workspaceName").asText()).isEqualTo("Riverside Academy");
        editor = signup("Ed Editor", "editor@example.com", token);

        call(post("/api/w/" + ws + "/invitations"), owner, Map.of("email", "issuer@example.com", "role", "ISSUER"), 200);
        issuer = signup("Isa Issuer", "issuer@example.com", lastLink("issuer@example.com", "/invite/"));

        JsonNode members = js(call(get("/api/w/" + ws + "/members"), owner, null, 200)).get("members");
        assertThat(members).hasSize(3);
        // An editor cannot manage members.
        call(post("/api/w/" + ws + "/invitations"), editor, Map.of("email", "x@example.com", "role", "VIEWER"), 403);
    }

    @Test @Order(2)
    void signOutPasswordResetAndCsrf() throws Exception {
        // State-changing requests with the session cookie need the X-Requested-With header.
        MvcResult r = mvc.perform(post("/api/workspaces").cookie(owner).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}")).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(403);

        Cookie s = call(post("/api/auth/login"), null, Map.of("email", "owner@example.com", "password", "correct horse 1"), 200)
                .getResponse().getCookie("ce_session");
        call(post("/api/auth/logout"), s, null, 200);
        call(get("/api/auth/me"), s, null, 401);

        call(post("/api/auth/login"), null, Map.of("email", "owner@example.com", "password", "wrong password"), 401);
        call(post("/api/auth/forgot-password"), null, Map.of("email", "owner@example.com"), 200);
        call(post("/api/auth/forgot-password"), null, Map.of("email", "nobody@example.com"), 200);
        String reset = lastLink("owner@example.com", "/reset-password?token=");
        owner = call(post("/api/auth/reset-password"), null, Map.of("token", reset, "password", "new password 22"), 200)
                .getResponse().getCookie("ce_session");
        call(post("/api/auth/reset-password"), null, Map.of("token", reset, "password", "again 1234"), 400);
        call(post("/api/auth/login"), null, Map.of("email", "owner@example.com", "password", "new password 22"), 200);
        assertThat(js(call(get("/api/auth/me"), owner, null, 200)).get("workspaces")).hasSize(1);
    }

    // ------------------------------------------------------------------ 2. design and publish

    @Test @Order(3)
    void editorCustomisesPreviewsAndPublishes() throws Exception {
        assertThat(js(call(get("/api/w/" + ws + "/templates/starters"), editor, null, 200))).hasSizeGreaterThanOrEqualTo(7);
        JsonNode t = js(call(post("/api/w/" + ws + "/templates"), editor, Map.of("starter", "participation"), 200));
        templateId = t.get("id").asLong();

        // Add a custom field and use it in the design.
        ArrayNode fields = (ArrayNode) t.get("fields");
        fields.addObject().put("key", "teamName").put("label", "Team name").put("type", "text").put("required", true).put("disclose", true);
        ObjectNode design = (ObjectNode) t.get("design");
        ArrayNode blocks = (ArrayNode) design.get("pages").get(0).get("blocks");
        blocks.insertObject(5).put("id", "team").put("type", "paragraph").set("props",
                json.createObjectNode().put("text", "Team: {{teamName}}").put("highlightValues", "bold").put("lineHeight", 1.5));
        ObjectNode test = (ObjectNode) t.get("testData");
        test.put("teamName", "The Comet Chasers");

        ObjectNode draft = json.createObjectNode();
        draft.set("design", design);
        draft.set("fields", fields);
        draft.set("testData", test);
        draft.put("revision", t.get("revision").asInt());
        JsonNode saved = js(call(put("/api/w/" + ws + "/templates/" + templateId), editor, draft, 200));
        assertThat(saved.get("problems")).isEmpty();

        // A stale revision is refused instead of silently overwriting.
        call(put("/api/w/" + ws + "/templates/" + templateId), editor, draft, 409);

        // Preview with sample data: HTML and PDF, no number assigned and nothing recorded.
        ObjectNode preview = json.createObjectNode();
        preview.set("design", design);
        preview.set("fields", fields);
        ObjectNode values = test.deepCopy();
        values.put("recipientName", "Bartholomew Maximilian Montgomery-Fitzgerald the Third of Westminster");
        preview.set("values", values);
        String html = call(post("/api/w/" + ws + "/templates/" + templateId + "/preview"), editor, preview, 200).getResponse().getContentAsString();
        assertThat(html).contains("The Comet Chasers").contains("PREVIEW").contains("Montgomery-Fitzgerald").doesNotContain("<script");
        byte[] pdf = call(post("/api/w/" + ws + "/templates/" + templateId + "/preview?format=pdf"), editor, preview, 200).getResponse().getContentAsByteArray();
        assertThat(new String(pdf, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM certificates", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT cert_seq FROM workspaces WHERE id = ?", Long.class, ws)).isZero();

        // Issuers cannot edit templates.
        call(post("/api/w/" + ws + "/templates/" + templateId + "/publish"), issuer, Map.of(), 403);
        JsonNode pub = js(call(post("/api/w/" + ws + "/templates/" + templateId + "/publish"), editor, Map.of("note", "First release"), 200));
        assertThat(pub.get("publishedVersion").asInt()).isEqualTo(1);
        assertThat(pub.get("hasUnpublishedChanges").asBoolean()).isFalse();

        // A later draft change does not touch the published version.
        ((ObjectNode) blocks.get(2).get("props")).put("text", "CHANGED DRAFT TITLE");
        draft.put("revision", pub.get("revision").asInt());
        JsonNode after = js(call(put("/api/w/" + ws + "/templates/" + templateId), editor, draft, 200));
        assertThat(after.get("hasUnpublishedChanges").asBoolean()).isTrue();
        assertThat(after.get("publishedVersion").asInt()).isEqualTo(1);
        String live = call(post("/api/w/" + ws + "/templates/" + templateId + "/preview-published"), issuer,
                Map.of("values", Map.of("recipientName", "X")), 200).getResponse().getContentAsString();
        assertThat(live).contains("CERTIFICATE OF PARTICIPATION").doesNotContain("CHANGED DRAFT TITLE");
        assertThat(js(call(get("/api/w/" + ws + "/templates/" + templateId + "/versions"), editor, null, 200))).hasSize(1);
    }

    // ------------------------------------------------------------------ 3/4. issue single, idempotency, PDF

    @Test @Order(4)
    void issuerIssuesOneCertificateIdempotently() throws Exception {
        Map<String, Object> values = Map.of("recipientName", "Zoë Okafor", "recipientEmail", "zoe@example.com", "eventName", "Robotics Challenge",
                "eventDate", "14-08-2026", "teamName", "Circuit Breakers");
        // Invalid input is explained per field and nothing is issued.
        JsonNode bad = js(call(post("/api/w/" + ws + "/certificates"), issuer, Map.of("templateId", templateId,
                "values", Map.of("eventDate", "31-02-2026")), 422));
        assertThat(bad.at("/details/fields/recipientName").asText()).contains("required");
        assertThat(bad.at("/details/fields/eventDate").asText()).contains("not a date");

        String key = UUID.randomUUID().toString();
        MvcResult first = call(post("/api/w/" + ws + "/certificates").header("Idempotency-Key", key), issuer,
                Map.of("templateId", templateId, "values", values), 201);
        JsonNode c = js(first);
        certId = c.get("id").asLong();
        certNo = c.get("certificateNo").asText();
        assertThat(certNo).matches("CERT-\\d{4}-00001");
        assertThat(c.get("values").get("eventDate").asText()).isEqualTo("2026-08-14");
        verifyCode = c.get("verifyUrl").asText().replaceAll(".*/v/", "");

        JsonNode again = js(call(post("/api/w/" + ws + "/certificates").header("Idempotency-Key", key), issuer,
                Map.of("templateId", templateId, "values", values), 200));
        assertThat(again.get("id").asLong()).isEqualTo(certId);
        call(post("/api/w/" + ws + "/certificates").header("Idempotency-Key", key), issuer,
                Map.of("templateId", templateId, "values", Map.of("recipientName", "Someone Else", "eventName", "E", "eventDate", "2026-01-01", "teamName", "T")), 409);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM certificates WHERE workspace_id = ?", Integer.class, ws)).isEqualTo(1);

        byte[] pdf = call(get("/api/w/" + ws + "/certificates/" + certId + "/pdf"), issuer, null, 200).getResponse().getContentAsByteArray();
        String text = pdfText(pdf);
        assertThat(text).contains("Zoë Okafor").contains("Robotics Challenge").contains("Circuit Breakers").contains(certNo)
                .contains("Riverside Academy").contains("14 August 2026").doesNotContain("PREVIEW");
        // Reprints return the original bytes.
        byte[] reprint = call(get("/api/w/" + ws + "/certificates/" + certId + "/pdf"), editor, null, 200).getResponse().getContentAsByteArray();
        assertThat(reprint).isEqualTo(pdf);
    }

    // ------------------------------------------------------------------ batch

    @Test @Order(5)
    void issuerRunsABatchWithCorrections() throws Exception {
        String csv = "recipientName,eventName,eventDate,teamName,recipientEmail\n"
                + "Ana Lima,Robotics Challenge,2026-08-14,Bolt,ana@example.com\n"
                + ",Robotics Challenge,2026-08-14,Bolt,\n"
                + "Ben Ito,Robotics Challenge,14/13/2026,Volt,not-an-email\n"
                + "Ana Lima,Robotics Challenge,2026-08-14,Bolt,ana@example.com\n";
        JsonNode parsed = js(call(multipart("/api/w/" + ws + "/files/parse").file(new MockMultipartFile("file", "batch.csv", "text/csv",
                csv.getBytes(StandardCharsets.UTF_8))), issuer, null, 200));
        assertThat(parsed.get("total").asInt()).isEqualTo(4);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (JsonNode r : parsed.get("rows")) {
            @SuppressWarnings("unchecked") Map<String, Object> m = json.convertValue(r, Map.class);
            m.remove("_row");
            rows.add(m);
        }
        JsonNode check = js(call(post("/api/w/" + ws + "/batches/validate"), issuer, Map.of("templateId", templateId, "rows", rows), 200));
        assertThat(check.get("invalid").asInt()).isEqualTo(2);
        assertThat(check.at("/rows/1/errors/recipientName").asText()).contains("required");
        assertThat(check.at("/rows/2/errors/eventDate").asText()).contains("not a date");
        assertThat(check.at("/rows/2/errors/recipientEmail").asText()).contains("not a valid e-mail");
        assertThat(check.at("/rows/3/duplicateOfRow").asInt()).isEqualTo(0);

        // Submitting with errors issues nothing.
        call(post("/api/w/" + ws + "/jobs").header("Idempotency-Key", "batch-1"), issuer, Map.of("templateId", templateId,
                "rows", rows.stream().map(v -> Map.of("values", v)).toList()), 422);

        // Correct the rows, drop the duplicate.
        rows.get(1).put("recipientName", "Chen Wei");
        rows.get(2).put("eventDate", "2026-12-14");
        rows.get(2).put("recipientEmail", "ben@example.com");
        rows.remove(3);
        assertThat(js(call(post("/api/w/" + ws + "/batches/validate"), issuer, Map.of("templateId", templateId, "rows", rows), 200))
                .get("invalid").asInt()).isZero();
        List<Map<String, Object>> jobRows = rows.stream().map(v -> Map.<String, Object>of("values", v)).toList();
        JsonNode job = js(call(post("/api/w/" + ws + "/jobs").header("Idempotency-Key", "batch-1"), issuer,
                Map.of("templateId", templateId, "rows", jobRows), 202));
        jobId = job.get("id").asLong();
        JsonNode replay = js(call(post("/api/w/" + ws + "/jobs").header("Idempotency-Key", "batch-1"), issuer,
                Map.of("templateId", templateId, "rows", jobRows), 200));
        assertThat(replay.get("id").asLong()).isEqualTo(jobId);

        JsonNode status = null;
        for (int i = 0; i < 120; i++) {
            status = js(call(get("/api/w/" + ws + "/jobs/" + jobId), issuer, null, 200));
            if (status.get("status").asText().startsWith("COMPLETED")) break;
            Thread.sleep(250);
        }
        assertThat(status.get("status").asText()).isEqualTo("COMPLETED");
        assertThat(status.get("succeeded").asInt()).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM certificates WHERE workspace_id = ?", Integer.class, ws)).isEqualTo(4);

        byte[] zip = call(get("/api/w/" + ws + "/jobs/" + jobId + "/zip"), issuer, null, 200).getResponse().getContentAsByteArray();
        int entries = 0;
        try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(zip))) {
            while (z.getNextEntry() != null) entries++;
        }
        assertThat(entries).isEqualTo(3);

        // The batch's first row now counts as already issued if it is submitted again.
        JsonNode dup = js(call(post("/api/w/" + ws + "/batches/validate"), issuer, Map.of("templateId", templateId, "rows", List.of(rows.get(0))), 200));
        assertThat(dup.at("/rows/0/alreadyIssuedAs").asText()).startsWith("CERT-");

        JsonNode found = js(call(get("/api/w/" + ws + "/certificates?q=chen"), issuer, null, 200));
        assertThat(found.get("total").asInt()).isEqualTo(1);
    }

    // ------------------------------------------------------------------ verify and revoke

    @Test @Order(6)
    void publicVerificationAndRevocation() throws Exception {
        JsonNode v = js(call(get("/api/public/verify/" + verifyCode), null, null, 200));
        assertThat(v.get("status").asText()).isEqualTo("ISSUED");
        assertThat(v.get("recipientName").asText()).isEqualTo("Zoë Okafor");
        assertThat(v.toString()).contains("Circuit Breakers").doesNotContain("zoe@example.com");

        call(post("/api/w/" + ws + "/certificates/" + certId + "/revoke"), editor, Map.of("reason", "Issued in error"), 403);
        call(post("/api/w/" + ws + "/certificates/" + certId + "/revoke"), issuer, Map.of("reason", ""), 422);
        JsonNode revoked = js(call(post("/api/w/" + ws + "/certificates/" + certId + "/revoke"), issuer, Map.of("reason", "Issued in error"), 200));
        assertThat(revoked.get("status").asText()).isEqualTo("REVOKED");
        assertThat(js(call(get("/api/public/verify/" + verifyCode), null, null, 200)).get("status").asText()).isEqualTo("REVOKED");

        // Disclosure settings are honoured; turning verification off hides the page.
        call(put("/api/w/" + ws + "/settings"), owner, Map.of("verification", Map.of("showRecipientName", false)), 200);
        assertThat(js(call(get("/api/public/verify/" + verifyCode), null, null, 200)).has("recipientName")).isFalse();
        call(put("/api/w/" + ws + "/settings"), owner, Map.of("verification", Map.of("enabled", false)), 200);
        call(get("/api/public/verify/" + verifyCode), null, null, 404);
        call(put("/api/w/" + ws + "/settings"), owner, Map.of("verification", Map.of("enabled", true, "showRecipientName", true)), 200);
        call(get("/api/public/verify/NOSUCHCODE1234"), null, null, 404);
    }

    // ------------------------------------------------------------------ isolation and API

    @Test @Order(7)
    void workspacesAreIsolated() throws Exception {
        otherOwner = signup("Other Owner", "other@example.com", null);
        otherWs = js(call(post("/api/workspaces"), otherOwner, Map.of("name", "Elsewhere Inc"), 200)).get("id").asLong();
        MockMultipartFile png = new MockMultipartFile("file", "logo.png", "image/png", tinyPng());
        long assetA = js(call(multipart("/api/w/" + ws + "/assets").file(png).param("name", "seal"), editor, null, 200)).get("id").asLong();

        for (String path : List.of("/api/w/" + ws, "/api/w/" + ws + "/templates", "/api/w/" + ws + "/templates/" + templateId,
                "/api/w/" + ws + "/certificates", "/api/w/" + ws + "/certificates/" + certId, "/api/w/" + ws + "/certificates/" + certId + "/pdf",
                "/api/w/" + ws + "/jobs/" + jobId + "/zip", "/api/w/" + ws + "/assets/" + assetA + "/content", "/api/w/" + ws + "/recipients")) {
            call(get(path), otherOwner, null, 404);
        }
        // Ids from workspace A do not resolve inside workspace B either.
        call(get("/api/w/" + otherWs + "/certificates/" + certId), otherOwner, null, 404);
        call(get("/api/w/" + otherWs + "/certificates/" + certId + "/pdf"), otherOwner, null, 404);
        call(get("/api/w/" + otherWs + "/templates/" + templateId), otherOwner, null, 404);
        call(get("/api/w/" + otherWs + "/assets/" + assetA + "/content"), otherOwner, null, 404);
        call(post("/api/w/" + otherWs + "/certificates"), otherOwner, Map.of("templateId", templateId, "values", Map.of()), 404);
        call(post("/api/w/" + ws + "/certificates/" + certId + "/revoke"), otherOwner, Map.of("reason", "nope nope"), 404);
        assertThat(js(call(get("/api/w/" + otherWs + "/certificates"), otherOwner, null, 200)).get("total").asInt()).isZero();
    }

    @Test @Order(8)
    void apiKeysUseTheSameRules() throws Exception {
        call(post("/api/w/" + ws + "/api-keys"), issuer, Map.of("name", "x", "role", "ISSUER"), 403);
        issuerKey = js(call(post("/api/w/" + ws + "/api-keys"), owner, Map.of("name", "ERP sync", "role", "ISSUER"), 200)).get("key").asText();
        String otherKey = js(call(post("/api/w/" + otherWs + "/api-keys"), otherOwner, Map.of("name", "B", "role", "ISSUER"), 200)).get("key").asText();

        // Import recipients, then issue for one by id.
        JsonNode imp = js(mvc.perform(post("/api/w/" + ws + "/recipients/import").header("Authorization", "Bearer " + issuerKey)
                .contentType(MediaType.APPLICATION_JSON).content("{\"rows\":[{\"name\":\"Dev Patel\",\"email\":\"dev@example.com\",\"externalRef\":\"S-1\","
                        + "\"data\":{\"teamName\":\"Rovers\"}},{\"name\":\"Kim Lee\",\"externalRef\":\"S-2\"}]}")).andReturn());
        assertThat(imp.get("created").asInt()).isEqualTo(2);
        MvcResult badImport = mvc.perform(post("/api/w/" + ws + "/recipients/import").header("Authorization", "Bearer " + issuerKey)
                .contentType(MediaType.APPLICATION_JSON).content("{\"rows\":[{\"name\":\"\",\"email\":\"bad\"}]}")).andReturn();
        assertThat(badImport.getResponse().getStatus()).isEqualTo(422);
        long recipientId = js(mvc.perform(get("/api/w/" + ws + "/recipients?q=dev").header("Authorization", "Bearer " + issuerKey)).andReturn())
                .at("/items/0/id").asLong();

        String body = json.writeValueAsString(Map.of("templateId", templateId, "recipientId", recipientId, "values",
                Map.of("recipientName", "Dev Patel", "eventName", "Hackathon", "eventDate", "2026-10-10", "teamName", "Rovers")));
        MvcResult viaApi = mvc.perform(post("/api/w/" + ws + "/certificates").header("Authorization", "Bearer " + issuerKey)
                .header("Idempotency-Key", "api-1").contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
        assertThat(viaApi.getResponse().getStatus()).as(viaApi.getResponse().getContentAsString()).isEqualTo(201);
        MvcResult apiInvalid = mvc.perform(post("/api/w/" + ws + "/certificates").header("Authorization", "Bearer " + issuerKey)
                .contentType(MediaType.APPLICATION_JSON).content("{\"templateId\":" + templateId + ",\"values\":{\"eventDate\":\"nope\"}}")).andReturn();
        assertThat(apiInvalid.getResponse().getStatus()).isEqualTo(422);

        // A key from workspace B cannot reach workspace A; a key cannot design.
        assertThat(mvc.perform(get("/api/w/" + ws + "/certificates").header("Authorization", "Bearer " + otherKey)).andReturn()
                .getResponse().getStatus()).isEqualTo(404);
        assertThat(mvc.perform(post("/api/w/" + ws + "/templates/" + templateId + "/publish").header("Authorization", "Bearer " + issuerKey))
                .andReturn().getResponse().getStatus()).isEqualTo(403);
        assertThat(mvc.perform(get("/api/w/" + ws + "/certificates").header("Authorization", "Bearer ce_invalid")).andReturn()
                .getResponse().getStatus()).isEqualTo(401);
    }

    @Test @Order(9)
    void versionsRestoreAndRoles() throws Exception {
        JsonNode restored = js(call(post("/api/w/" + ws + "/templates/" + templateId + "/versions/1/restore"), editor, null, 200));
        assertThat(restored.get("design").toString()).doesNotContain("CHANGED DRAFT TITLE");
        long userId = js(call(get("/api/w/" + ws + "/members"), owner, null, 200)).get("members").findValues("email").stream()
                .filter(n -> n.asText().equals("issuer@example.com")).count();
        assertThat(userId).isEqualTo(1);
        // The last owner cannot be removed or demoted.
        long ownerId = js(call(get("/api/auth/me"), owner, null, 200)).at("/user/id").asLong();
        call(put("/api/w/" + ws + "/members/" + ownerId), owner, Map.of("role", "EDITOR"), 409);
        call(delete("/api/w/" + ws + "/members/" + ownerId), owner, null, 409);
    }

    static byte[] tinyPng() {
        return java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==");
    }
}
