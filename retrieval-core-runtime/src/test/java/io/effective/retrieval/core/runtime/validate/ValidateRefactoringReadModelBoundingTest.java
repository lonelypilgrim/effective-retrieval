package io.effective.retrieval.core.runtime.validate;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.validate.SeverityMatrix.Domains;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 151 T018 (TQ item 5, FR-008) — a synthetic ~500-caller fixture: caller findings capped to the
 * per-domain cap (50); truncated=true; omittedCount = total − kept; non-null section-disambiguated
 * followupHandle; every caller REVIEW + INFERRED.
 */
class ValidateRefactoringReadModelBoundingTest {

    private final ValidateRefactoringReadModel readModel = new ValidateRefactoringReadModel();

    private static GraphSnapshot highFanInGraph(int callerCount) {
        ValidateRefactoringFixtures.Builder b = ValidateRefactoringFixtures.builder()
                .add("java.method:org.x.Context#getConceptService()", "java.method", "getConceptService",
                        "Context.java");
        for (int i = 0; i < callerCount; i++) {
            String caller = String.format("java.method:org.x.Caller%04d#m()", i);
            b.add(caller, "java.method", "m", "Caller.java")
                    .link(caller, "java.method:org.x.Context#getConceptService()", "calls", Confidence.INFERRED);
        }
        return b.build();
    }

    @Test
    void callerFindingsAreCappedAtFiftyWithTruncationMetadata() {
        GraphSnapshot g = highFanInGraph(433);
        ValidationResult result = readModel.validate(g, "java.method:org.x.Context#getConceptService()",
                ChangeType.SIGNATURE_CHANGE, null, null, null, true);

        List<Finding> callers = result.findings().stream()
                .filter(f -> f.domain().equals(Domains.JAVA_CALLER)).toList();
        assertThat(callers).hasSize(ValidateRefactoringReadModel.MAX_FINDINGS_PER_DOMAIN);
        assertThat(result.findingsTruncated()).isTrue();
        assertThat(result.omittedCount()).isEqualTo(433 - 50);
        assertThat(result.followupHandle()).isNotNull().startsWith(Domains.JAVA_CALLER + "@after=");
    }

    @Test
    void everyCappedCallerIsReviewAndInferred() {
        GraphSnapshot g = highFanInGraph(120);
        ValidationResult result = readModel.validate(g, "java.method:org.x.Context#getConceptService()",
                ChangeType.SIGNATURE_CHANGE, null, null, null, true);
        assertThat(result.findings()).filteredOn(f -> f.domain().equals(Domains.JAVA_CALLER))
                .allSatisfy(f -> {
                    assertThat(f.severity()).isEqualTo(Severity.REVIEW);
                    assertThat(f.confidence()).isEqualTo("INFERRED");
                });
    }

    @Test
    void underCapSubjectIsNotTruncated() {
        GraphSnapshot g = highFanInGraph(10);
        ValidationResult result = readModel.validate(g, "java.method:org.x.Context#getConceptService()",
                ChangeType.SIGNATURE_CHANGE, null, null, null, true);
        assertThat(result.findingsTruncated()).isFalse();
        assertThat(result.omittedCount()).isZero();
        assertThat(result.followupHandle()).isNull();
    }

    @Test
    void exactlyAtTheCapDoesNotTruncate() {
        // gate-4 #5 (cap boundary): exactly MAX_FINDINGS_PER_DOMAIN callers → all kept, no truncation.
        GraphSnapshot g = highFanInGraph(ValidateRefactoringReadModel.MAX_FINDINGS_PER_DOMAIN);
        ValidationResult result = readModel.validate(g, "java.method:org.x.Context#getConceptService()",
                ChangeType.SIGNATURE_CHANGE, null, null, null, true);
        assertThat(result.findings()).filteredOn(f -> f.domain().equals(Domains.JAVA_CALLER))
                .hasSize(ValidateRefactoringReadModel.MAX_FINDINGS_PER_DOMAIN);
        assertThat(result.findingsTruncated()).isFalse();
        assertThat(result.omittedCount()).isZero();
        assertThat(result.followupHandle()).isNull();
    }

    @Test
    void oneOverTheCapTruncatesExactlyOne() {
        // gate-4 #5 (cap boundary): cap+1 callers → kept = cap, omittedCount = 1, truncated, followupHandle set.
        int over = ValidateRefactoringReadModel.MAX_FINDINGS_PER_DOMAIN + 1;
        GraphSnapshot g = highFanInGraph(over);
        ValidationResult result = readModel.validate(g, "java.method:org.x.Context#getConceptService()",
                ChangeType.SIGNATURE_CHANGE, null, null, null, true);
        assertThat(result.findings()).filteredOn(f -> f.domain().equals(Domains.JAVA_CALLER))
                .hasSize(ValidateRefactoringReadModel.MAX_FINDINGS_PER_DOMAIN);
        assertThat(result.findingsTruncated()).isTrue();
        assertThat(result.omittedCount()).isEqualTo(1);
        assertThat(result.followupHandle()).isNotNull().startsWith(Domains.JAVA_CALLER + "@after=");
    }
}
