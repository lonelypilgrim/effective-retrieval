package io.effective.retrieval.core.runtime.validate;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import org.junit.jupiter.api.Test;

/**
 * Feature 235 (FR-003b/FR-004/FR-006) — the subject-bearing {@code validate_refactoring} read model splits
 * the old {@code snapshot == null || empty || unresolved-subject → not_indexed} guard so that:
 * <ul>
 *   <li>a loaded-but-empty index (snapshot != null, artifactCount() == 0) → {@code subject_not_found}
 *       (191 I-A: an empty index is an honest present index, NOT not_indexed);</li>
 *   <li>an UNKNOWN subject on a NON-empty index → {@code subject_not_found} (fixes the pre-existing lie
 *       that told an agent to re-index a present project for any unknown id);</li>
 *   <li>a null/blank subject on a present index → {@code subject_not_found};</li>
 *   <li>{@code snapshot == null} → {@code not_indexed} (the only true unbound case, preserved);</li>
 *   <li>a KNOWN subject on a non-empty index → unchanged (the common case).</li>
 * </ul>
 * Also pins the corrected hints (not_indexed no longer mentions the subject; subject_not_found does NOT
 * instruct an unconditional re-index).
 */
class ValidateRefactoringSubjectNotFoundTest {

    private final ValidateRefactoringReadModel readModel = new ValidateRefactoringReadModel();

    private static GraphSnapshot nonEmpty() {
        return ValidateRefactoringFixtures.builder()
                .add("java.class:org.x.Foo", "java.class", "Foo", "Foo.java")
                .build();
    }

    private static GraphSnapshot loadedButEmpty() {
        return new GraphSnapshotStore().build("g", "g", java.util.List.of(), java.util.List.of());
    }

    @Test
    void loadedButEmptyIndexIsSubjectNotFoundNotNotIndexed() {
        ValidationResult result = readModel.validate(loadedButEmpty(), "java.class:org.x.Foo",
                ChangeType.DELETE, null, null, null, true);
        assertThat(result.status()).isEqualTo(ValidationResult.STATUS_SUBJECT_NOT_FOUND);
        assertThat(result.status()).isNotEqualTo(ValidationResult.STATUS_NOT_INDEXED);
        assertThat(result.safe()).isFalse();
    }

    @Test
    void unknownSubjectOnNonEmptyIndexIsSubjectNotFoundNotNotIndexed() {
        ValidationResult result = readModel.validate(nonEmpty(), "java.class:org.x.DoesNotExist",
                ChangeType.DELETE, null, null, null, true);
        assertThat(result.status()).isEqualTo(ValidationResult.STATUS_SUBJECT_NOT_FOUND);
    }

    @Test
    void nullOrBlankSubjectOnPresentIndexIsSubjectNotFound() {
        assertThat(readModel.validate(nonEmpty(), null, ChangeType.DELETE, null, null, null, true).status())
                .isEqualTo(ValidationResult.STATUS_SUBJECT_NOT_FOUND);
        assertThat(readModel.validate(nonEmpty(), "  ", ChangeType.DELETE, null, null, null, true).status())
                .isEqualTo(ValidationResult.STATUS_SUBJECT_NOT_FOUND);
    }

    @Test
    void nullSnapshotIsStillNotIndexed() {
        ValidationResult result = readModel.validate(null, "java.class:org.x.Foo",
                ChangeType.DELETE, null, null, null, true);
        assertThat(result.status()).isEqualTo(ValidationResult.STATUS_NOT_INDEXED);
    }

    @Test
    void knownSubjectOnNonEmptyIndexIsUnchangedOk() {
        ValidationResult result = readModel.validate(nonEmpty(), "java.class:org.x.Foo",
                ChangeType.DELETE, null, null, null, true);
        assertThat(result.status()).isEqualTo(ValidationResult.STATUS_OK);
    }

    @Test
    void notIndexedHintNoLongerMentionsTheSubjectAndSubjectNotFoundHintDoesNotSayRunIndex() {
        // FR-003b: the corrected not_indexed hint drops the "or the subject id is unknown" clause.
        assertThat(ValidationResult.NOT_INDEXED_HINT).doesNotContain("subject");
        assertThat(ValidationResult.NOT_INDEXED_HINT).contains("index");
        // The subject_not_found hint must NOT instruct an unconditional re-index (no "run `index`").
        assertThat(ValidationResult.SUBJECT_NOT_FOUND_HINT).doesNotContain("run `index`");
        assertThat(ValidationResult.SUBJECT_NOT_FOUND_HINT).contains("subject id");
    }
}
