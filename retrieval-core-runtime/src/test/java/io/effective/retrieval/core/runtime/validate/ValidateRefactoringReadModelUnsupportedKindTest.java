package io.effective.retrieval.core.runtime.validate;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 151 T022 (TQ item 10 + item 11 error half, C-A/Q6) — a java.field subject (and any other unsupported kind)
 * → validation.unsupported_subject_kind, NEVER overall=SAFE; signature-change on a non-method + move on a
 * non-class/entity → validation.unsupported_change_type; unknown id → not_indexed. None is ever SAFE.
 */
class ValidateRefactoringReadModelUnsupportedKindTest {

    private final ValidateRefactoringReadModel readModel = new ValidateRefactoringReadModel();

    private static GraphSnapshot graph() {
        return ValidateRefactoringFixtures.builder()
                .add("java.field:org.x.Foo#bar", "java.field", "bar", "Foo.java")
                .add("java.class:org.x.Foo", "java.class", "Foo", "Foo.java")
                .add("db.table:T", "db.table", "T", "schema.xml")
                .build();
    }

    @Test
    void javaFieldSubjectIsUnsupportedKindNeverSafe() {
        ValidationResult result = readModel.validate(graph(), "java.field:org.x.Foo#bar", ChangeType.DELETE,
                null, null, null, true);
        assertThat(result.status()).isEqualTo(ValidationResult.STATUS_UNSUPPORTED_KIND);
        assertThat(result.recoveryHint()).isEqualTo(ValidationResult.UNSUPPORTED_KIND_HINT);
        assertThat(result.overall()).isNull();
        assertThat(result.safe()).isFalse();
        assertThat(result.findings()).isEmpty();
    }

    @Test
    void signatureChangeOnNonMethodIsUnsupportedChangeTypeNeverSafe() {
        ValidationResult result = readModel.validate(graph(), "java.class:org.x.Foo", ChangeType.SIGNATURE_CHANGE,
                null, null, null, true);
        assertThat(result.status()).isEqualTo(ValidationResult.STATUS_UNSUPPORTED_CHANGE_TYPE);
        assertThat(result.overall()).isNull();
        assertThat(result.safe()).isFalse();
    }

    @Test
    void moveOnNonClassEntityIsUnsupportedChangeTypeNeverSafe() {
        ValidationResult result = readModel.validate(graph(), "db.table:T", ChangeType.MOVE,
                null, null, "schema2.xml", true);
        assertThat(result.status()).isEqualTo(ValidationResult.STATUS_UNSUPPORTED_CHANGE_TYPE);
        assertThat(result.safe()).isFalse();
    }

    @Test
    void unknownIdOnIndexedProjectIsSubjectNotFoundNeverSafe() {
        // Feature 235 (FR-003b) re-baseline + pre-existing-lie fix: an UNKNOWN subject id on a fully-indexed
        // (non-empty) project is subject_not_found, NOT not_indexed — the old behavior falsely told the agent
        // to re-index a present project for any unknown id.
        ValidationResult result = readModel.validate(graph(), "java.class:org.x.DoesNotExist", ChangeType.DELETE,
                null, null, null, true);
        assertThat(result.status()).isEqualTo(ValidationResult.STATUS_SUBJECT_NOT_FOUND);
        assertThat(result.safe()).isFalse();
    }

    /** Feature 500 (FR-005): the one permitted change to the refusal is its hint, which names the new kinds. */
    static final String HINT_500 = "validate_refactoring supports java.class, java.interface, java.enum, java.record, "
            + "java.annotation, java.method, spring.bean, jpa.entity, and db.table; java.field (and any other kind) "
            + "is unsupported. Pass a supported artifact id.";

    /**
     * Feature 500 (T012, FR-005): a field, an enum constant and a record component look like parts of a type but
     * are not type subjects. Each gets the whole refusal envelope, unchanged apart from the hint, on every change.
     */
    @ParameterizedTest
    @ValueSource(strings = {"java.field:p.Mode#weight", "java.enum_constant:p.Mode#FAST",
            "java.record_component:p.Point#x"})
    void aMemberOfATypeIsRefusedWithTheWholeEnvelope(String id) throws Exception {
        String kind = id.substring(0, id.indexOf(':'));
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.enum:p.Mode", "java.enum", "Mode", "src/main/java/p/Mode.java")
                .add("java.record:p.Point", "java.record", "Point", "src/main/java/p/Point.java")
                .add(id, kind, id.substring(id.indexOf('#') + 1), "src/main/java/p/X.java")
                .build();
        ObjectMapper json = new ObjectMapper();
        // The whole envelope: status, the literal new hint, and nothing else (no subject, findings or advisories).
        String expected = json.writeValueAsString(new ValidationResult(ValidationResult.STATUS_UNSUPPORTED_KIND,
                HINT_500, null, null, null, List.of(), false, 0, null, Map.of(), Map.of(), List.of(), List.of(),
                null, null, null));
        for (ChangeType change : ChangeType.values()) {
            ValidationResult r = readModel.validate(g, id, change, "Other", "m(int)", "r.Moved", true);
            assertThat(r.status()).as(change.name()).isEqualTo(ValidationResult.STATUS_UNSUPPORTED_KIND);
            assertThat(r.recoveryHint()).as(change.name()).isEqualTo(HINT_500);
            assertThat(r.findings()).isEmpty();
            assertThat(r.overall()).isNull();
            assertThat(r.safe()).isFalse();
            assertThat(json.writeValueAsString(r)).as(change.name()).isEqualTo(expected);
        }
    }

    /** Feature 500 (diff gate r1): the change-type hint no longer says move is java.class/jpa.entity only. */
    static final String CHANGE_TYPE_HINT_500 = "changeType must be one of rename, delete, signature-change "
            + "(java.method only), or move (Java types and jpa.entity only: java.class, java.interface, java.enum, "
            + "java.record, java.annotation, jpa.entity).";

    /**
     * A signature-change on a new type kind is refused like one on a class, and the hint it gets is true for it: an
     * enum, a record or an annotation type can be moved.
     */
    @ParameterizedTest
    @ValueSource(strings = {"java.enum:p.Mode", "java.record:p.Point", "java.annotation:p.Audited"})
    void aSignatureChangeOnANewTypeKindGetsTheWholeChangeTypeRefusal(String id) throws Exception {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add(id, id.substring(0, id.indexOf(':')), id.substring(id.lastIndexOf('.') + 1),
                        "src/main/java/p/X.java")
                .build();
        ObjectMapper json = new ObjectMapper();
        String expected = json.writeValueAsString(new ValidationResult(
                ValidationResult.STATUS_UNSUPPORTED_CHANGE_TYPE, CHANGE_TYPE_HINT_500, null, null, null, List.of(),
                false, 0, null, Map.of(), Map.of(), List.of(), List.of(), null, null, null));
        ValidationResult r = readModel.validate(g, id, ChangeType.SIGNATURE_CHANGE, null, "m(int)", null, true);
        assertThat(json.writeValueAsString(r)).isEqualTo(expected);
        assertThat(ValidationResult.UNSUPPORTED_CHANGE_TYPE_HINT).isEqualTo(CHANGE_TYPE_HINT_500);
        assertThat(SeverityMatrix.TYPE_KINDS).allSatisfy(k -> assertThat(CHANGE_TYPE_HINT_500).contains(k + ","));
    }

    /** The served constant is the literal text of contracts/subject-kinds.md, not just a string that names kinds. */
    @Test
    void theHintNamesEveryAcceptedKindInTheContractOrder() {
        assertThat(ValidationResult.UNSUPPORTED_KIND_HINT).isEqualTo(HINT_500);
        assertThat(SeverityMatrix.TYPE_KINDS).allSatisfy(k -> assertThat(HINT_500).contains(k + ","));
    }

    @Test
    void errorPathsAreNeverSafeUnlikeARealZeroFindingSafe() {
        // Distinct: a real SAFE answer vs the error envelopes (item 11 pairing).
        GraphSnapshot withLeaf = ValidateRefactoringFixtures.builder()
                .add("java.class:org.x.Leaf", "java.class", "Leaf", "Leaf.java").build();
        assertThat(readModel.validate(withLeaf, "java.class:org.x.Leaf", ChangeType.DELETE, null, null, null,
                true).safe()).isTrue();
        assertThat(readModel.validate(graph(), "java.field:org.x.Foo#bar", ChangeType.DELETE, null, null, null,
                true).safe()).isFalse();
    }
}
