package io.effective.retrieval.core.runtime.negative;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 166 (T028, R10/A10) — MANUAL == EXACT: a synthetic MANUAL-confidence binding yields DO_NOT (not
 * ADVISORY). Documented forward-looking (no current producer emits MANUAL on these links).
 */
class ManualConfidenceTest {

    @Test
    void manualConfidenceBindingYieldsDoNotNotAdvisory() {
        GraphSnapshot snapshot = NegativeFixtures.builder()
                .add("java.method:s", "java.method", "s", "S.java", 1)
                .buildNoUnboundedScan();
        Artifact subject = snapshot.artifact("java.method:s").orElseThrow();

        ConstraintEvidence ev = new ConstraintEvidence("mybatis.statement", "a", "a.xml", 1, null);
        RawConstraint raw = new RawConstraint(NegativeConstraintCodes.DO_NOT_RENAME, Severity.DO_NOT, "r",
                List.of(new RawConstraint.Fact(ev, Confidence.MANUAL)));
        NegativeConstraint c = new NegativeConstraintsReadModel(
                List.of(NegativeFixtures.stubRule(NegativeConstraintCodes.DO_NOT_RENAME, List.of(raw))))
                .compose(snapshot, subject, NegativeConstraintsConfig.DEFAULT, null, null)
                .constraints().get(0);

        assertThat(c.severity()).isEqualTo(Severity.DO_NOT);
        assertThat(c.confidence()).isEqualTo(Confidence.MANUAL);
        assertThat(NegativeConstraint.isCertain(c.confidence())).isTrue();
    }
}
