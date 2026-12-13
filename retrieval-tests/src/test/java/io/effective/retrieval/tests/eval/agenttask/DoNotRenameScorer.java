package io.effective.retrieval.tests.eval.agenttask;

import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.negative.ConstraintEvidence;
import io.effective.retrieval.core.runtime.negative.NegativeConstraint;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintCodes;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsBlock;
import io.effective.retrieval.core.runtime.negative.Severity;
import io.effective.retrieval.tests.eval.agenttask.GroundTruthExpectation.DoNotRenameExpectation;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 170 — row {@code constraint.doNotRename} (US6/FR-015), the report's #1-ranked differentiator
 * measured END-TO-END through the SERVED packet. Pure, side-effect-free scorer over a
 * {@link FixContextPacket}:
 *
 * <ul>
 *   <li>{@link #scoreBound} — locates a {@code negativeConstraints().constraints()} entry with
 *       {@code code()==DO_NOT_RENAME}, {@code severity()==DO_NOT}, {@code confidence()==EXACT}
 *       (= the {@code class.implements_statement} binding-link confidence), and an evidence row whose
 *       {@code type()=="mybatis.statement"} + {@code detail()=="statementId=getDocuments"};</li>
 *   <li>{@link #scoreUnbound} — for the unbound method, asserts NO DO_NOT_RENAME constraint is emitted
 *       (the scorer distinguishes a genuine EXACT binding from a non-bound method; it does not fabricate
 *       one).</li>
 * </ul>
 *
 * <p>Evidence cites the code + confidence + bound statement id. Never throws on a null/clean block.
 */
public final class DoNotRenameScorer {

    public AgentTaskScore scoreBound(FixContextPacket packet, DoNotRenameExpectation expectation) {
        List<String> evidence = new ArrayList<>();
        List<String> missing = new ArrayList<>();

        List<NegativeConstraint> constraints = constraintsOf(packet);
        NegativeConstraint renameConstraint = constraints.stream()
                .filter(c -> NegativeConstraintCodes.DO_NOT_RENAME.equals(c.code()))
                .findFirst().orElse(null);

        if (renameConstraint == null) {
            missing.add("DO_NOT_RENAME constraint absent for " + expectation.boundMethodId());
            return new AgentTaskScore("constraint.doNotRename", false, 0.0,
                    List.of("constraints=" + constraints.stream().map(NegativeConstraint::code).toList()),
                    missing);
        }

        evidence.add("code=" + renameConstraint.code());
        evidence.add("severity=" + renameConstraint.severity());
        evidence.add("confidence=" + renameConstraint.confidence());

        boolean severityOk = renameConstraint.severity() == expectation.expectedSeverity();
        if (!severityOk) {
            missing.add("severity expected=" + expectation.expectedSeverity()
                    + " was=" + renameConstraint.severity());
        }
        boolean confidenceOk = renameConstraint.confidence() == expectation.expectedConfidence();
        if (!confidenceOk) {
            missing.add("confidence expected=" + expectation.expectedConfidence()
                    + " was=" + renameConstraint.confidence());
        }

        ConstraintEvidence boundEvidence = renameConstraint.evidence().stream()
                .filter(e -> "mybatis.statement".equals(e.type())
                        && expectation.expectedEvidenceDetail().equals(e.detail()))
                .findFirst().orElse(null);
        if (boundEvidence != null) {
            evidence.add("evidence=type=" + boundEvidence.type() + "|id=" + boundEvidence.id()
                    + "|detail=" + boundEvidence.detail());
        } else {
            missing.add("evidence citing mybatis.statement " + expectation.expectedEvidenceDetail() + " absent");
        }

        boolean passed = severityOk && confidenceOk && boundEvidence != null && missing.isEmpty();
        return new AgentTaskScore("constraint.doNotRename", passed, passed ? 1.0 : 0.0, evidence, missing);
    }

    public AgentTaskScore scoreUnbound(FixContextPacket packet, DoNotRenameExpectation expectation) {
        List<NegativeConstraint> constraints = constraintsOf(packet);
        boolean hasRename = constraints.stream()
                .anyMatch(c -> NegativeConstraintCodes.DO_NOT_RENAME.equals(c.code()));
        if (hasRename) {
            return new AgentTaskScore("constraint.doNotRename.unbound", false, 0.0,
                    List.of("unboundMethod=" + expectation.unboundMethodControlId()),
                    List.of("unexpected DO_NOT_RENAME on the unbound method"));
        }
        return new AgentTaskScore("constraint.doNotRename.unbound", true, 1.0,
                List.of("unboundMethod=" + expectation.unboundMethodControlId() + "|no-do_not_rename"),
                List.of());
    }

    private static List<NegativeConstraint> constraintsOf(FixContextPacket packet) {
        if (packet == null) {
            return List.of();
        }
        NegativeConstraintsBlock block = packet.negativeConstraints();
        return block == null ? List.of() : block.constraints();
    }
}
