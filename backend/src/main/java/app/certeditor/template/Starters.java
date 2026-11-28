package app.certeditor.template;

import app.certeditor.common.Json;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The starter gallery: bundled designs in classpath:starters/*.json. "blank" is the empty page. */
@Component
public class Starters {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Starter(String key, String name, String category, String description, int order, JsonNode design,
                          List<FieldDef> fields, Map<String, Object> testData, String docType) {
        /** CERTIFICATE (issued to people) or BROCHURE (exported and shared). */
        public String type() { return "BROCHURE".equals(docType) ? "BROCHURE" : "CERTIFICATE"; }
    }

    private final Map<String, Starter> byKey = new LinkedHashMap<>();

    public Starters() throws IOException {
        List<Starter> all = new ArrayList<>();
        for (Resource r : new PathMatchingResourcePatternResolver().getResources("classpath:starters/*.json")) {
            try (InputStream in = r.getInputStream()) {
                all.add(Json.MAPPER.readValue(in, Starter.class));
            }
        }
        all.sort(Comparator.comparingInt(Starter::order));
        all.forEach(s -> byKey.put(s.key(), s));
        if (!byKey.containsKey("blank")) throw new IllegalStateException("starters/blank.json is missing");
    }

    public Starter get(String key) { return byKey.get(key); }

    public Starter blank() { return byKey.get("blank"); }

    public List<Map<String, Object>> summaries() {
        return byKey.values().stream().map(s -> Map.<String, Object>of("key", s.key(), "name", s.name(), "category", s.category(),
                "description", s.description(), "fieldCount", s.fields().size(), "docType", s.type())).toList();
    }
}
