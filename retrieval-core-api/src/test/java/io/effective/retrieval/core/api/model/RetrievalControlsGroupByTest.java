package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;

/** Feature 407 (FR-001, FR-007): the {@code groupBy} component and its back-compat constructor. */
class RetrievalControlsGroupByTest {

    @Test
    void theRecordDefaultIsTheFlatPage() {
        assertThat(RetrievalControls.defaults().groupBy()).isEqualTo(GroupBy.NONE);
    }

    @Test
    void aNullGroupByResolvesToNone() {
        assertThat(RetrievalControls.defaults().withGroupBy(null).groupBy()).isEqualTo(GroupBy.NONE);
    }

    @Test
    void withGroupByRoundTripsAndKeepsTheQueryMode() {
        RetrievalControls grouped = RetrievalControls.defaults().withQueryMode("verbatim")
                .withGroupBy(GroupBy.FILE);
        assertThat(grouped.groupBy()).isEqualTo(GroupBy.FILE);
        assertThat(grouped.queryMode()).isEqualTo("verbatim");
        assertThat(grouped.withQueryMode("auto").groupBy())
                .as("the last component added before 407 must carry groupBy through its copy")
                .isEqualTo(GroupBy.FILE);
    }

    @Test
    void theBackCompatConstructorAtThePriorArityDefaultsItToNone() {
        RetrievalControls prior = new RetrievalControls(0.25, 20, 32768, 8, 8, 200, true,
                Set.of(), Set.of(), DetailLevel.STANDARD, QueryFilters.empty(), false, false, false,
                null, Set.of(), false, false, true, false, false, false, null, null, false, false,
                null, false, "verbatim");
        assertThat(prior.groupBy()).isEqualTo(GroupBy.NONE);
        assertThat(prior.queryMode()).isEqualTo("verbatim");
    }

    @Test
    void theBackCompatConstructorAtFeature402sArityCarriesSubjectAnchorAndDefaultsGroupBy() {
        RetrievalControls prior = new RetrievalControls(0.25, 20, 32768, 8, 8, 200, true,
                Set.of(), Set.of(), DetailLevel.STANDARD, QueryFilters.empty(), false, false, false,
                null, Set.of(), false, false, true, false, false, false, null, null, false, false,
                null, false, "verbatim", true);
        assertThat(prior.groupBy()).isEqualTo(GroupBy.NONE);
        assertThat(prior.subjectAnchor()).isTrue();
    }

    @Test
    void withSubjectAnchorCarriesGroupBy() {
        assertThat(RetrievalControls.defaults().withGroupBy(GroupBy.FILE).withSubjectAnchor(true).groupBy())
                .isEqualTo(GroupBy.FILE);
    }

    @Test
    void theCursorFingerprintIgnoresTheProjection() {
        // FR-007: the same rows in the same order, so a cursor resumes across projections.
        RetrievalControls flat = RetrievalControls.defaults().withMaxResults(7).withQueryMode("verbatim");
        RetrievalControls grouped = flat.withGroupBy(GroupBy.FILE);
        assertThat(SearchCursorCodec.fingerprint("Greeter", "java.class", null, grouped))
                .isEqualTo(SearchCursorCodec.fingerprint("Greeter", "java.class", null, flat));
        // Non-vacuity: the fingerprint DOES see a result-set-defining control.
        assertThat(SearchCursorCodec.fingerprint("Greeter", "java.class", null, flat.withSemanticGroupExpand(true)))
                .isNotEqualTo(SearchCursorCodec.fingerprint("Greeter", "java.class", null, flat));
    }
}
