package app.certeditor.common;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** JSON stored in TEXT columns. */
public final class Json {
    public static final ObjectMapper MAPPER = new ObjectMapper().registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, false);
    private static final TypeReference<LinkedHashMap<String, Object>> MAP = new TypeReference<>() { };

    private Json() { }

    public static String write(Object o) {
        try { return o == null ? null : MAPPER.writeValueAsString(o); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    public static Map<String, Object> map(String s) {
        try { return s == null || s.isBlank() ? new LinkedHashMap<>() : MAPPER.readValue(s, MAP); } catch (Exception e) { return new LinkedHashMap<>(); }
    }

    public static JsonNode tree(String s) {
        try { return s == null || s.isBlank() ? null : MAPPER.readTree(s); } catch (Exception e) { return null; }
    }

    public static <T> List<T> list(String s, Class<T> type) {
        try {
            return s == null || s.isBlank() ? List.of()
                    : MAPPER.readValue(s, MAPPER.getTypeFactory().constructCollectionType(List.class, type));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static <T> T convert(Object o, Class<T> type) { return MAPPER.convertValue(o, type); }
}
