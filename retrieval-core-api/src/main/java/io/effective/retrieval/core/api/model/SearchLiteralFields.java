package io.effective.retrieval.core.api.model;

import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

/**
 * Feature 472: the reserved field keys whose values are a declaration's <b>literal content</b>, the text
 * a developer wrote inside its body, initializer or annotations. They are distinct from the
 * declaration's identity and structure (id, kind, name, package, containing type, parameter and return
 * types, modifiers, imports), which {@link SearchableText#flatten} also writes as standalone words.
 *
 * <p>The BM25 suppression policy's verbatim-token support reads only this text. A composite query token
 * such as {@code c.patient.patientId} is support when the row's literal content holds it. A package
 * ({@code org.openmrs}), a kind ({@code java.method}) or a parameter type ({@code java.util.Date}) is
 * never support merely because the row's own structure names it (diff gate r1, Critical).
 *
 * <p>A plugin opts a value in by writing it under one of these keys; core and the index read the keys
 * without knowing which plugin produced them. Values may be strings or lists of them. A map contributes
 * only its {@value #MAP_VALUE_KEY} entry: the {@code {value, line}} literal and the
 * {@code {annotation, member, value}} annotation entry both name their other keys after structure (the
 * annotation's type name, a line number), which must not become support.
 */
public final class SearchLiteralFields {

    /** Feature 470: a member's body string literals (values only, capped, credentials withheld). */
    public static final String BODY_STRING_LITERALS = "bodyStringLiterals";

    /** Feature 287: the distinctive body string literals, as an ordered {@code {value, line}} list. */
    public static final String DISTINCTIVE_STRING_LITERALS = "distinctiveStringLiterals";

    /** The member values written in a declaration's annotations. */
    public static final String ANNOTATION_VALUES = "annotationValues";

    /** Feature 298: a field's scrubbed initializer source text. */
    public static final String INITIALIZER_VALUE = "value";

    /** The one entry of a map-valued item that holds literal content. */
    public static final String MAP_VALUE_KEY = "value";

    /** Every reserved key, in the order {@link #literalText} reads them. */
    public static final List<String> KEYS = List.of(
            BODY_STRING_LITERALS, DISTINCTIVE_STRING_LITERALS, ANNOTATION_VALUES, INITIALIZER_VALUE);

    private SearchLiteralFields() {
    }

    /**
     * The literal content of {@code fields}, with one line per value. The result is empty when no
     * reserved key holds a value.
     */
    public static String literalText(Map<String, Object> fields) {
        if (fields == null || fields.isEmpty()) {
            return "";
        }
        StringJoiner joiner = new StringJoiner("\n");
        for (String key : KEYS) {
            append(joiner, fields.get(key));
        }
        return joiner.toString();
    }

    private static void append(StringJoiner joiner, Object value) {
        if (value == null) {
            return;
        }
        if (value instanceof Map<?, ?> map) {
            append(joiner, map.get(MAP_VALUE_KEY));
        } else if (value instanceof Iterable<?> iterable) {
            iterable.forEach(item -> append(joiner, item));
        } else {
            String text = String.valueOf(value);
            if (!text.isEmpty()) {
                joiner.add(text);
            }
        }
    }
}
