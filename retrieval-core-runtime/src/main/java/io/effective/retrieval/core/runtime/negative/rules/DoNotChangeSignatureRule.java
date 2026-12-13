package io.effective.retrieval.core.runtime.negative.rules;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.negative.ConstraintEvidence;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintCodes;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintRule;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsConfig;
import io.effective.retrieval.core.runtime.negative.RawConstraint;
import io.effective.retrieval.core.runtime.negative.Severity;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Feature 166 (FR-007/R3/Q4) — DO_NOT_CHANGE_SIGNATURE for a {@code java.method} whose declaring TYPE is the
 * source of ≥1 {@code class.implements_statement} link (the type namespaces ≥1 MyBatis statement). The
 * declaring type may be a {@code java.interface} (the common mapper) OR a concrete {@code java.class} DAO (the
 * MyBatis namespace fallback resolution; see {@code ClassImplementsStatementLinkExtractor}); the binding is
 * real for BOTH, so the rule fires for both kinds.
 *
 * <p><b>Deliberate over-fire (Q4)</b>: this fires for ANY method on a statement-namespacing mapper type,
 * INCLUDING a method whose own name matches no statementId — a signature change on any such method can break
 * param binding / proxy generation. The broad trigger is the safe conservative choice.
 */
public final class DoNotChangeSignatureRule implements NegativeConstraintRule {

    static final String REASON =
            "This method's declaring type namespaces MyBatis statements; changing the method signature "
                    + "can break the XML statement binding (parameter mapping / proxy generation).";

    @Override
    public String code() {
        return NegativeConstraintCodes.DO_NOT_CHANGE_SIGNATURE;
    }

    @Override
    public boolean appliesTo(Artifact subject) {
        return RuleSupport.KIND_JAVA_METHOD.equals(subject.kind());
    }

    @Override
    public List<RawConstraint> evaluate(GraphSnapshot snapshot, Artifact subject,
                                        NegativeConstraintsConfig config, List<String> diagnostics) {
        String declaringTypeId = RuleSupport.declaringTypeId(snapshot, subject.id());
        if (declaringTypeId == null) {
            return List.of();
        }
        List<RawConstraint.Fact> facts = new ArrayList<>();
        for (Link link : snapshot.linksFrom(declaringTypeId)) {
            if (!RuleSupport.LINK_CLASS_IMPLEMENTS_STATEMENT.equals(link.type())) {
                continue;
            }
            String statementId = link.targetId();
            Optional<Artifact> statement = snapshot.artifact(statementId);
            if (statement.isEmpty()
                    || !RuleSupport.KIND_MYBATIS_STATEMENT.equals(statement.get().kind())) {
                continue;
            }
            String boundStatementId = RuleSupport.stringField(statement.get(), RuleSupport.FIELD_STATEMENT_ID);
            String detail = boundStatementId == null ? null : "statementId=" + boundStatementId;
            ConstraintEvidence evidence = RuleSupport.artifactEvidence(snapshot, statementId, detail);
            facts.add(new RawConstraint.Fact(evidence, link.confidence()));
        }
        if (facts.isEmpty()) {
            return List.of();
        }
        return List.of(new RawConstraint(code(), Severity.DO_NOT, REASON, facts));
    }
}
