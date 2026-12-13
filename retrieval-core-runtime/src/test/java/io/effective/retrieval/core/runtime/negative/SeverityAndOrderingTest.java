package io.effective.retrieval.core.runtime.negative;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 166 (T004) — severity derivation + deterministic ordering via {@link NegativeConstraintsReadModel}.
 *
 * <ul>
 *   <li>DO_NOT ⇔ every supporting fact EXACT/MANUAL; ANY INFERRED/HEURISTIC → ADVISORY (weakest-link,
 *       FR-003/SC-002).</li>
 *   <li>Evidence sorted {@code (type,id,file,line)} with null file/line last.</li>
 *   <li>Constraints ordered {@code (severity DO_NOT<ADVISORY, code asc, full-sorted-evidence-id-tuple)}
 *       (FR-012/R4).</li>
 *   <li>FR-016: severity and confidence are DISTINCT fields; a DO_NOT is NEVER derived from non-certain
 *       evidence.</li>
 * </ul>
 */
class SeverityAndOrderingTest {

    private static GraphSnapshot snapshot() {
        return NegativeFixtures.builder()
                .add("java.method:s", "java.method", "s", "S.java", 1)
                .buildNoUnboundedScan();
    }

    private static Artifact subject(GraphSnapshot snapshot) {
        return snapshot.artifact("java.method:s").orElseThrow();
    }

    private static ConstraintEvidence ev(String type, String id, String file, Integer line) {
        return new ConstraintEvidence(type, id, file, line, null);
    }

    private static NegativeConstraintsBlock compose(List<NegativeConstraintRule> rules) {
        GraphSnapshot snapshot = snapshot();
        return new NegativeConstraintsReadModel(rules)
                .compose(snapshot, subject(snapshot), NegativeConstraintsConfig.DEFAULT, null, null);
    }

    @Test
    void allExactFactsYieldDoNot() {
        RawConstraint raw = new RawConstraint(NegativeConstraintCodes.DO_NOT_RENAME, Severity.DO_NOT, "r",
                List.of(new RawConstraint.Fact(ev("mybatis.statement", "a", "a.xml", 1), Confidence.EXACT),
                        new RawConstraint.Fact(ev("mybatis.statement", "b", "b.xml", 2), Confidence.MANUAL)));
        NegativeConstraintsBlock block = compose(List.of(
                NegativeFixtures.stubRule(NegativeConstraintCodes.DO_NOT_RENAME, List.of(raw))));
        NegativeConstraint c = block.constraints().get(0);
        assertThat(c.severity()).isEqualTo(Severity.DO_NOT);
        // weakest band across EXACT + MANUAL is a certain band.
        assertThat(NegativeConstraint.isCertain(c.confidence())).isTrue();
    }

    @Test
    void anyInferredFactDowngradesToAdvisoryWeakestLink() {
        RawConstraint raw = new RawConstraint(NegativeConstraintCodes.DO_NOT_RENAME, Severity.DO_NOT, "r",
                List.of(new RawConstraint.Fact(ev("mybatis.statement", "a", "a.xml", 1), Confidence.EXACT),
                        new RawConstraint.Fact(ev("mybatis.statement", "b", "b.xml", 2), Confidence.INFERRED)));
        NegativeConstraint c = compose(List.of(
                NegativeFixtures.stubRule(NegativeConstraintCodes.DO_NOT_RENAME, List.of(raw))))
                .constraints().get(0);
        assertThat(c.severity()).isEqualTo(Severity.ADVISORY);
        assertThat(c.confidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void heuristicFactIsWeakestBand() {
        RawConstraint raw = new RawConstraint(NegativeConstraintCodes.DO_NOT_EDIT_GENERATED, Severity.DO_NOT, "r",
                List.of(new RawConstraint.Fact(ev("t", "a", "a.xml", 1), Confidence.INFERRED),
                        new RawConstraint.Fact(ev("t", "b", "b.xml", 2), Confidence.HEURISTIC)));
        NegativeConstraint c = compose(List.of(
                NegativeFixtures.stubRule(NegativeConstraintCodes.DO_NOT_EDIT_GENERATED, List.of(raw))))
                .constraints().get(0);
        assertThat(c.severity()).isEqualTo(Severity.ADVISORY);
        assertThat(c.confidence()).isEqualTo(Confidence.HEURISTIC);
    }

    @Test
    void fr016SeverityAndConfidenceAreDistinctFieldsAndDoNotNeverFromNonCertain() {
        // An ADVISORY constraint can still carry an INFERRED confidence — proving the two are separate axes.
        RawConstraint raw = new RawConstraint(NegativeConstraintCodes.DO_NOT_MOVE_CLASS, Severity.DO_NOT, "r",
                List.of(new RawConstraint.Fact(ev("spring.bean", "a", "a.xml", 1), Confidence.INFERRED)));
        NegativeConstraint c = compose(List.of(
                NegativeFixtures.stubRule(NegativeConstraintCodes.DO_NOT_MOVE_CLASS, List.of(raw))))
                .constraints().get(0);
        // Distinct fields: severity downgraded but confidence retains the underlying band.
        assertThat(c.severity()).isEqualTo(Severity.ADVISORY);
        assertThat(c.confidence()).isEqualTo(Confidence.INFERRED);
        // Audit the whole block: no DO_NOT constraint may carry a non-certain confidence (FR-016/SC-002).
        for (NegativeConstraint constraint : composeAllAxes().constraints()) {
            if (constraint.severity() == Severity.DO_NOT) {
                assertThat(NegativeConstraint.isCertain(constraint.confidence())).isTrue();
            }
        }
    }

    private static NegativeConstraintsBlock composeAllAxes() {
        RawConstraint doNot = new RawConstraint(NegativeConstraintCodes.DO_NOT_RENAME, Severity.DO_NOT, "r",
                List.of(new RawConstraint.Fact(ev("mybatis.statement", "z", "z.xml", 1), Confidence.EXACT)));
        RawConstraint advisory = new RawConstraint(NegativeConstraintCodes.DO_NOT_MOVE_CLASS, Severity.DO_NOT, "r",
                List.of(new RawConstraint.Fact(ev("spring.bean", "a", "a.xml", 1), Confidence.HEURISTIC)));
        return compose(List.of(
                NegativeFixtures.stubRule(NegativeConstraintCodes.DO_NOT_RENAME, List.of(doNot)),
                NegativeFixtures.stubRule(NegativeConstraintCodes.DO_NOT_MOVE_CLASS, List.of(advisory))));
    }

    @Test
    void evidenceSortedByTypeIdFileLineWithNullsLast() {
        RawConstraint raw = new RawConstraint(NegativeConstraintCodes.DO_NOT_RENAME, Severity.DO_NOT, "r",
                List.of(new RawConstraint.Fact(ev("mybatis.statement", "b", null, null), Confidence.EXACT),
                        new RawConstraint.Fact(ev("mybatis.statement", "a", "a.xml", 5), Confidence.EXACT),
                        new RawConstraint.Fact(ev("class.implements_statement", "x", "x.xml", 1),
                                Confidence.EXACT)));
        NegativeConstraint c = compose(List.of(
                NegativeFixtures.stubRule(NegativeConstraintCodes.DO_NOT_RENAME, List.of(raw))))
                .constraints().get(0);
        // type asc first: class.implements_statement < mybatis.statement; then id asc (a before b);
        // null file/line sorts after a populated one for the same type/id ordering.
        assertThat(c.evidence().stream().map(ConstraintEvidence::id).toList())
                .containsExactly("x", "a", "b");
        assertThat(c.primaryEvidence().id()).isEqualTo("x");
    }

    @Test
    void constraintsOrderedBySeverityThenCodeThenEvidenceTuple() {
        RawConstraint advisory = new RawConstraint(NegativeConstraintCodes.DO_NOT_EDIT_GENERATED,
                Severity.ADVISORY, "r",
                List.of(new RawConstraint.Fact(ev("t", "g", "g.java", 1), Confidence.HEURISTIC)));
        RawConstraint doNotRename = new RawConstraint(NegativeConstraintCodes.DO_NOT_RENAME, Severity.DO_NOT, "r",
                List.of(new RawConstraint.Fact(ev("mybatis.statement", "m", "m.xml", 1), Confidence.EXACT)));
        RawConstraint doNotTable = new RawConstraint(
                NegativeConstraintCodes.DO_NOT_EDIT_TABLE_WITHOUT_MIGRATION, Severity.DO_NOT, "r",
                List.of(new RawConstraint.Fact(ev("changeset.creates_table", "c", "c.xml", 1), Confidence.EXACT)));
        NegativeConstraintsBlock block = compose(List.of(
                NegativeFixtures.stubRule(NegativeConstraintCodes.DO_NOT_EDIT_GENERATED, List.of(advisory)),
                NegativeFixtures.stubRule(NegativeConstraintCodes.DO_NOT_RENAME, List.of(doNotRename)),
                NegativeFixtures.stubRule(NegativeConstraintCodes.DO_NOT_EDIT_TABLE_WITHOUT_MIGRATION,
                        List.of(doNotTable))));
        // DO_NOT before ADVISORY; within DO_NOT, code asc (do_not_edit_table... < do_not_rename).
        assertThat(block.constraints().stream().map(NegativeConstraint::code).toList())
                .containsExactly(
                        NegativeConstraintCodes.DO_NOT_EDIT_TABLE_WITHOUT_MIGRATION,
                        NegativeConstraintCodes.DO_NOT_RENAME,
                        NegativeConstraintCodes.DO_NOT_EDIT_GENERATED);
    }
}
