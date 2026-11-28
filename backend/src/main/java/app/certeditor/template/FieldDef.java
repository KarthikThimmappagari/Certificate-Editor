package app.certeditor.template;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * One input of a template: the data-entry form, the CSV columns and the validation rules are all
 * generated from the template's list of these, so they cannot drift from the design.
 *
 * @param key          placeholder name used in the design: {{recipientName}}
 * @param type         text | email | date | number | select | image
 * @param disclose     shown on the public verification page when verification is on
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FieldDef(String key, String label, String type, boolean required, String defaultValue,
                       List<String> options, Integer maxLength, Double min, Double max, String help, boolean disclose) {

    public static final List<String> TYPES = List.of("text", "email", "date", "number", "select", "image");

    public String labelOrKey() { return label == null || label.isBlank() ? key : label; }

    public int maxLen() { return maxLength == null || maxLength <= 0 ? 500 : Math.min(maxLength, 5000); }
}
