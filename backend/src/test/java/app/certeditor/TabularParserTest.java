package app.certeditor;

import app.certeditor.recipient.TabularParser;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** The shipped sample files parse, including quoted CSV values and real Excel dates. */
class TabularParserTest {
    private final TabularParser parser = new TabularParser();

    @Test
    void sampleCsv() throws Exception {
        TabularParser.Table t = parser.parse("batch.csv", Files.readAllBytes(Path.of("../samples/batch-participation.csv")));
        assertThat(t.headers()).startsWith("recipientName", "recipientEmail", "eventName", "eventDate");
        assertThat(t.rows()).hasSize(6);
        assertThat(t.rows().get(2).get("recipientName")).isEqualTo("Maximilian Alexander Montgomery-Fitzgerald");
        assertThat(t.rows().get(0).get("_row")).isEqualTo("2");
    }

    @Test
    void sampleXlsxWithExcelDates() throws Exception {
        TabularParser.Table t = parser.parse("batch.xlsx", Files.readAllBytes(Path.of("../samples/batch-participation.xlsx")));
        assertThat(t.rows()).hasSize(3);
        assertThat(t.rows().get(0).get("eventDate")).isEqualTo("2026-08-14");
        assertThat(t.rows().get(1).get("eventDate")).isEqualTo("14-08-2026");
    }

    @Test
    void semicolonsQuotesAndBom() {
        String csv = "﻿name;note\r\n\"Doe; Jane\";\"said \"\"hi\"\"\"\r\n\r\n";
        TabularParser.Table t = parser.parse("x.csv", csv.getBytes(StandardCharsets.UTF_8));
        assertThat(t.headers()).containsExactly("name", "note");
        assertThat(t.rows()).hasSize(1);
        assertThat(t.rows().get(0).get("name")).isEqualTo("Doe; Jane");
        assertThat(t.rows().get(0).get("note")).isEqualTo("said \"hi\"");
    }
}
