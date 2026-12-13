package io.effective.retrieval.core.runtime.validate;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 151 T027 (TQ item 15, I-D) — the candidate id built from {@code simpleName(<param-types>)} matches
 * the FR-007 normative examples EXACTLY (no whitespace, generic type verbatim); {@code <declaringFQCN>} is
 * taken from the subject id.
 */
class ValidateRefactoringReadModelNewSignatureGrammarTest {

    @Test
    void normativeOverloadExampleMatchesExactly() {
        String candidate = ValidateRefactoringReadModel.candidateId(
                "java.method:org.openmrs.Allergies#add(Allergy)", "java.method", ChangeType.SIGNATURE_CHANGE,
                null, "add(int,Allergy)");
        assertThat(candidate).isEqualTo("java.method:org.openmrs.Allergies#add(int,Allergy)");
    }

    @Test
    void genericTypeIsKeptVerbatimNoWhitespaceNoErasure() {
        String candidate = ValidateRefactoringReadModel.candidateId(
                "java.method:org.openmrs.api.AllergyService#setAllergies(Patient,Allergies)", "java.method",
                ChangeType.SIGNATURE_CHANGE, null, "setAllergies(Patient,Collection<Allergy>)");
        assertThat(candidate).isEqualTo(
                "java.method:org.openmrs.api.AllergyService#setAllergies(Patient,Collection<Allergy>)");
    }

    @Test
    void declaringFqcnIsTakenFromTheSubjectIdNotReDerived() {
        String candidate = ValidateRefactoringReadModel.candidateId(
                "java.method:a.b.c.Outer$Inner#m()", "java.method", ChangeType.SIGNATURE_CHANGE, null,
                "m(int)");
        assertThat(candidate).isEqualTo("java.method:a.b.c.Outer$Inner#m(int)");
    }

    @Test
    void renameTypeCandidateReplacesSimpleNameKeepingPackage() {
        String candidate = ValidateRefactoringReadModel.candidateId(
                "java.class:org.x.OldName", "java.class", ChangeType.RENAME, "NewName", null);
        assertThat(candidate).isEqualTo("java.class:org.x.NewName");
    }

    @Test
    void blankNewNameOrSignatureYieldsNullCandidate() {
        assertThat(ValidateRefactoringReadModel.candidateId("java.class:org.x.Foo", "java.class",
                ChangeType.RENAME, null, null)).isNull();
        assertThat(ValidateRefactoringReadModel.candidateId("java.method:org.x.Foo#m()", "java.method",
                ChangeType.SIGNATURE_CHANGE, null, "  ")).isNull();
    }
}
