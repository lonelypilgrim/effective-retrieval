package io.effective.retrieval.core.api.model;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Feature 299 (T006): the {@code subject_seed.*} codes exist with the pinned values and are in {@code all()}. */
class SearchDiagnosticCodesSubjectSeedTest {

    @Test
    void subjectSeedCodesHavePinnedValues() {
        assertThat(SearchDiagnosticCodes.SUBJECT_SEED_APPLIED).isEqualTo("subject_seed.applied");
        assertThat(SearchDiagnosticCodes.SUBJECT_SEED_NO_SUBJECT).isEqualTo("subject_seed.no_subject");
    }

    @Test
    void subjectSeedCodesAreRegisteredInAll() {
        assertThat(SearchDiagnosticCodes.all())
                .contains(SearchDiagnosticCodes.SUBJECT_SEED_APPLIED,
                        SearchDiagnosticCodes.SUBJECT_SEED_NO_SUBJECT);
    }
}
