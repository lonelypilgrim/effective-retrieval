package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/** Feature 472 (plan D7): the literal content the BM25 verbatim-token support reads. */
class SearchLiteralFieldsTest {

    private static Map<String, Object> javaMember() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("containingType", "org.openmrs.api.PatientService");
        fields.put("packageName", "org.openmrs.api");
        fields.put("parameterTypes", List.of("java.util.Date"));
        fields.put("returnType", "java.lang.String");
        fields.put("imports", List.of("org.openmrs.Patient"));
        fields.put("annotations", List.of("org.springframework.transaction.annotation.Transactional"));
        return fields;
    }

    @Test
    void readsOnlyTheReservedKeysInKeyOrderOneValuePerLine() {
        Map<String, Object> fields = javaMember();
        fields.put(SearchLiteralFields.INITIALIZER_VALUE, "\"x\"");
        fields.put(SearchLiteralFields.ANNOTATION_VALUES, List.of("/patients"));
        fields.put(SearchLiteralFields.BODY_STRING_LITERALS, List.of("select p.patientId from Patient p", "ok"));

        assertThat(SearchLiteralFields.literalText(fields))
                .isEqualTo("select p.patientId from Patient p\nok\n/patients\n\"x\"");
    }

    @Test
    void structureAloneGivesNoText() {
        assertThat(SearchLiteralFields.literalText(javaMember())).isEmpty();
        assertThat(SearchLiteralFields.literalText(Map.of())).isEmpty();
        assertThat(SearchLiteralFields.literalText(null)).isEmpty();
    }

    @Test
    void aMapContributesOnlyItsValueEntryAndNullsAndEmptiesAreSkipped() {
        Map<String, Object> literal = new TreeMap<>();
        literal.put("value", "_domainkey");
        literal.put("line", 7);
        Map<String, Object> annotation = new TreeMap<>();
        annotation.put("annotation", "RequestMapping");
        annotation.put("member", "path");
        annotation.put("value", "\"/auth/login\"");
        Map<String, Object> marker = new TreeMap<>();
        marker.put("annotation", "Transactional");
        marker.put("member", "");
        marker.put("value", "");
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put(SearchLiteralFields.DISTINCTIVE_STRING_LITERALS, Arrays.asList(literal, null, ""));
        fields.put(SearchLiteralFields.ANNOTATION_VALUES, List.of(annotation, marker));
        fields.put(SearchLiteralFields.BODY_STRING_LITERALS, List.of());

        // The annotation's type name, its member name and the line number are structure, not content.
        assertThat(SearchLiteralFields.literalText(fields)).isEqualTo("_domainkey\n\"/auth/login\"");
    }

    @Test
    void theKeysAreTheFourLiteralBearingFields() {
        assertThat(SearchLiteralFields.KEYS).containsExactly(
                "bodyStringLiterals", "distinctiveStringLiterals", "annotationValues", "value");
    }
}
