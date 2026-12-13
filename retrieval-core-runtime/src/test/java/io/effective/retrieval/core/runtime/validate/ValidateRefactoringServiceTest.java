package io.effective.retrieval.core.runtime.validate;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 151 T033 — the shared {@link ValidateRefactoringService}: a null project root / null store →
 * not_indexed; an unparseable change type with no snapshot → not_indexed (snapshot absence wins); the service
 * never throws on degenerate inputs.
 */
class ValidateRefactoringServiceTest {

    private final ValidateRefactoringService service = new ValidateRefactoringService();

    @Test
    void nullProjectRootYieldsNotIndexed() {
        ValidationResult result = service.validate(null, "java.class:org.x.Foo", "rename", "Bar", null, null,
                true, null);
        assertThat(result.status()).isEqualTo(ValidationResult.STATUS_NOT_INDEXED);
        assertThat(result.safe()).isFalse();
    }

    @Test
    void nullStoreYieldsNotIndexed() {
        ValidationResult result = service.validate(java.nio.file.Path.of("/tmp/nope"),
                "java.class:org.x.Foo", "delete", null, null, null, true, null);
        assertThat(result.status()).isEqualTo(ValidationResult.STATUS_NOT_INDEXED);
    }

    @Test
    void blankSubjectIdYieldsNotIndexed() {
        ValidationResult result = service.validate(null, "  ", "rename", null, null, null, true, null);
        assertThat(result.status()).isEqualTo(ValidationResult.STATUS_NOT_INDEXED);
    }

    @Test
    void unparseableChangeTypeWithNoSnapshotStillNotIndexed() {
        // Snapshot absence is decided first; the unsupported_change_type path requires a resolved subject.
        ValidationResult result = service.validate(null, "java.class:org.x.Foo", "frobnicate", null, null,
                null, true, null);
        assertThat(result.status()).isEqualTo(ValidationResult.STATUS_NOT_INDEXED);
    }
}
