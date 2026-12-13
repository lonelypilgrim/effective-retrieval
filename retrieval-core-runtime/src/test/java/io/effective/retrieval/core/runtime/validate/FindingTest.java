package io.effective.retrieval.core.runtime.validate;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Feature 151 T009 — {@link Finding} shape + the deterministic total order (FR-005). */
class FindingTest {

    private static Finding f(Severity sev, String conf, String dependentId) {
        return new Finding("spring.injection", sev, conf, dependentId, "spring.bean", "injects",
                List.of("configured_as:spring.bean:x"),
                new Finding.Evidence("a.xml", 10, 12), "note", "update the ref= in a.xml");
    }

    @Test
    void carriesAllFieldsIncludingViaAndRemediation() {
        Finding finding = f(Severity.BREAKING, "EXACT", "spring.bean:a");
        assertThat(finding.domain()).isEqualTo("spring.injection");
        assertThat(finding.severity()).isEqualTo(Severity.BREAKING);
        assertThat(finding.confidence()).isEqualTo("EXACT");
        assertThat(finding.dependentId()).isEqualTo("spring.bean:a");
        assertThat(finding.dependentKind()).isEqualTo("spring.bean");
        assertThat(finding.linkType()).isEqualTo("injects");
        assertThat(finding.via()).containsExactly("configured_as:spring.bean:x");
        assertThat(finding.evidence().sourcePath()).isEqualTo("a.xml");
        assertThat(finding.evidence().lineStart()).isEqualTo(10);
        assertThat(finding.remediation()).isEqualTo("update the ref= in a.xml");
    }

    @Test
    void nullViaBecomesEmptyImmutableList() {
        Finding finding = new Finding("d", Severity.SAFE, "EXACT", "id", "k", "lt", null, null, null, null);
        assertThat(finding.via()).isEmpty();
    }

    @Test
    void orderSortsBySeverityDescThenConfidenceThenDependentId() {
        List<Finding> findings = new ArrayList<>(List.of(
                f(Severity.REVIEW, "INFERRED", "z"),
                f(Severity.BREAKING, "EXACT", "b"),
                f(Severity.BREAKING, "EXACT", "a"),
                f(Severity.REVIEW, "HEURISTIC", "a"),
                f(Severity.REVIEW, "INFERRED", "a")));
        findings.sort(Finding.ORDER);

        assertThat(findings).extracting(Finding::severity, Finding::confidence, Finding::dependentId)
                .containsExactly(
                        tuple(Severity.BREAKING, "EXACT", "a"),
                        tuple(Severity.BREAKING, "EXACT", "b"),
                        tuple(Severity.REVIEW, "INFERRED", "a"),
                        tuple(Severity.REVIEW, "INFERRED", "z"),
                        tuple(Severity.REVIEW, "HEURISTIC", "a"));
    }

    private static org.assertj.core.groups.Tuple tuple(Object... values) {
        return org.assertj.core.groups.Tuple.tuple(values);
    }
}
